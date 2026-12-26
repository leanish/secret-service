# secret-service reference

What an integration needs to know. New here? Start with the [README](../README.md).

## Getting started

| Artifact (`io.github.leanish:…`) | What it has |
| --- | --- |
| `secret-service-core` | The API, the executors, inline values, `SecretStore` for other backends |
| `secret-service-aws` | `AwsSecretsManagerStore` |
| `secret-service-jwt` | `HmacJwtGenerator`: HS512 tokens for calling other services |
| `secret-service-testkit` | An in-memory store, a recording listener, and a `SecretService` over known values |

They need Java 21. Nothing is released yet. Until then, a Gradle build can use a checkout next to it, which needs JDK 25 to compile. In `settings.gradle.kts`:

```kotlin
includeBuild("../secret-service")
```

and in `build.gradle.kts`, with `mavenCentral()` among the repositories:

```kotlin
implementation("io.github.leanish:secret-service-core:0.1.0-SNAPSHOT")
```

The examples below also need the artifact they use from the table, and whatever else they show, such as a JDBC driver or Micrometer. With `{"username": "app", "password": "example"}` in the environment variable `DB_CREDENTIALS`:

```java
final class Database {

    private final SecretExecutor<CredentialsSecret> login;

    Database(SecretService secrets) {
        this.login = secrets.executorBuilderFor("DB_CREDENTIALS", CredentialsSecret.class).build();
    }

    Connection connect(String url) throws SQLException {
        return login.run(credentials ->
                DriverManager.getConnection(url, credentials.getUsername(), credentials.getPassword()));
    }
}
```

```java
SecretService secrets = SecretService.builder()
        .propertySource(System::getenv)          // returns null when there is no such property
        .build();
Connection connection = new Database(secrets).connect(url);
```

- **Create one service per application,** and build each executor once, where the secret is needed. Both are safe to share between threads.
- **`run` calls the action on the same thread,** returns what it returns and throws what it throws. If the secret has to be read first and that fails, `run` throws that failure without calling the action.
- **Don't keep the value outside the action:** a copy isn't refreshed, and the library can't stop an action from making one.

## Reading from a store

```java
AwsSecretsManagerStore store = AwsSecretsManagerStore.create();    // close it when the application stops
SecretService secrets = SecretService.builder()
        .propertySource(System::getenv)
        .store(store)
        .externalReferencePrefix("aws-secret:")
        .build();
```

A property that starts with the prefix is a reference: with `DB_CREDENTIALS` set to `aws-secret:prod/database`, the same `Database` uses the stored secret `prod/database`, whose value has the same format. Any other value is the secret itself.

**Choose a prefix that no secret in a property can start with** (only a `RawSecret` could), because what follows it is sent to the store as a name. An empty one, or one that starts with whitespace or `{`, is refused. The other way round, a reference with a mistake in its prefix is read as the secret: a `RawSecret` takes it, and the other types fail at `build()` because it isn't JSON.

**When it is read.** The property is read when the executor is built, so a change to it needs a new executor. A secret in the property itself is parsed then, and never changes for that executor. A stored one is read on the first run, or before it by a refresh by hand if the executor has no `withAutoUpdateOn`, so building never fails because of the store.

**`AwsSecretsManagerStore`** takes a name or a full ARN, and reads the versions `AWSCURRENT` and `AWSPREVIOUS`. The secret has to be text (`SecretString`). `create()` uses the SDK's default region and credentials, and gives each call 10 seconds, retries included. To configure the client, pass your own, with a finite timeout, and close it yourself.

**For another backend,** implement `SecretStore`: the current and the previous version of a secret, empty when there is none, and an unchecked exception, without the payload, for anything else. It has to be safe for concurrent use.

### Secret types

| Type | JSON |
| --- | --- |
| `SimpleSecret` | `{"secret": "…"}` |
| `CredentialsSecret` | `{"username": "…", "password": "…"}` |
| `JwtSecret` | `{"JWT_SECRET": "…"}` |
| `Map` | any object of strings |
| `RawSecret` | anything, not parsed, such as a key stored as plain text |
| your own class | an object Jackson can bind, with snake_case names |

Except for `RawSecret`, a payload has to be one JSON object without repeated keys, and the values that a built-in type takes have to be strings. The map has all the keys, and the other types ignore those they don't know.

**Your own class** has to be immutable, because concurrent actions share one instance. Its constructor must not use the executor that is reading it, which would wait for itself. Check its fields in its constructor, because a missing one may arrive as null, and mask its `toString` with `SecretMask`.

## Recovering from a rotation

Name the exception that means "this secret was rejected":

```java
SecretExecutor<CredentialsSecret> login = secrets.executorBuilderFor("ORDERS_LOGIN", CredentialsSecret.class)
        .withAutoUpdateOn(IllegalSecretException.class)
        .build();

login.run(credentials -> {
    Response response = client.login(credentials.getUsername(), credentials.getPassword());
    if (response.status() == 401) {
        throw new IllegalSecretException("The orders service rejected the credentials");
    }
    return response;
});
```

After such a failure of a stored secret, the action can run once more, with the first of these:

1. the version that another run has found meanwhile;
2. the store's current version, if it isn't the one that failed;
3. the store's previous version, if the current one is the one that failed and this one is different.

If one of these reads fails, it doesn't go on to the next.

The version that succeeds is normally used from then on, the previous one included, until it is rejected or refreshed. A refresh during the retry wins over it.

Three rules for the action:

- **The whole action has to be safe to run twice.**
- **Throw that exception only when the secret was rejected.** A timeout or a missing permission says nothing about it. Only what the action throws counts, subclasses included, not its cause. Other exceptions are never retried.
- **Don't use this for decryption.** Failing to decrypt says nothing about a rotation, and the previous version could bring back a key that was removed on purpose.

**If it can't recover:**

| What happened | What `run` throws |
| --- | --- |
| There is no version to try, or the secret is in the property itself | The action's exception |
| Reading a version failed | The action's exception, with that failure as a suppressed one |
| The second attempt failed too | The second exception, with the first one suppressed |

In all of these the rejected version of a stored secret is forgotten, and the next run asks for the current one again, unless another run has found one that works.

## Refreshing

### By time

A run reads a stored secret again when it is 5 minutes old, so a change in the store arrives without a restart. There is no background thread. These settings of the service say when, and all are on by default:

| Setting | Default | What it does | To turn it off |
| --- | --- | --- | --- |
| `refreshInterval` | 5 minutes | How long a value is used before a run reads the store again. `withRefreshInterval` sets it for one executor | `withoutRefreshInterval()` |
| `refreshAhead` | on | Reads again **a little before** the interval passes, from a random moment on, much more likely the closer it is to the end: about 2 % of the interval before it on average, 10 % at most | `refreshAhead(false)` |
| `maxAgeIfError` | 1 hour | While that read **fails**, goes on with the value until this long after it was last read | `maxAgeIfError(Duration.ZERO)` |

With the defaults:

| Time since the value was read | What a run does |
| --- | --- |
| Up to 4 minutes 30 seconds | Uses it |
| Until minute 5 | From a random moment on, about 6 seconds before minute 5 on average, one run reads the store. The others use the value they have, without waiting |
| Until minute 60 | Reads the store before going on. Only if that fails, uses the old value, and so do the runs of the next 30 seconds at most, without asking again |
| Longer | Reads the store. If that fails, `run` throws the failure |

- **So a value is older than the interval only while the store fails,** not because it is slow or nobody used the executor. Once a read has failed, the others don't wait for the next tries either. For a strict limit, turn `maxAgeIfError` off: a store that is down when the interval passes then stops the runs.
- **With an interval of an hour or more, raise `maxAgeIfError` too.** It counts from the last read, so when it isn't longer than the interval it leaves no margin: runs fail once the interval passes, if the store is still down.
- **Any failure counts,** also a secret that was deleted or can't be parsed. To stop using a secret at once, revoke it where it is accepted.
- **After a failure,** a run tries again once a tenth of the interval has passed, a minute at most. If the value gets too old before that, the next run tries at once.
- **An outage doesn't go unnoticed.** Each failed refresh is logged as a warning while the old value is still used, and as an error, once, when it is too old and runs start to fail. To raise an alarm, use the same two moments in the service's [`lifecycleListener`](#listeners): `onTimedRefreshFailure` and `onStaleVersionDropped`, which `CountingLifecycleListener` counts as `timedRefreshFailure` and `staleVersionDropped`. With the defaults, an alarm on the first one leaves you up to 55 minutes to react: less if no run came just after minute 5, and none if the first one comes after minute 60.
- **Setting the computer's date back doesn't make a value last longer, and neither does suspending the machine.** Time is measured with both the service's `clock` and `System.nanoTime()`, and the longer one is used. A date set forward does make a value older.
- **For practically no limit,** give `maxAgeIfError` a very long duration, such as `Duration.ofDays(3650)`. Then only `timedRefreshFailure` tells you that the store is down.
- **Without a refresh interval,** nothing expires: a value is used until an action rejects it, someone refreshes it by hand or the application restarts. The store isn't asked meanwhile, so nothing tells you that it is down or that the value is old.
- **With `withAutoUpdateOn`,** the run that finds a new version tries it, and it is kept once an action succeeds with it. Meanwhile the others use the old one, but only until its interval passes. If an action rejects the old value during an outage, there is nothing else to try: the value is dropped, and runs fail until the store answers.

These are known techniques: *refresh-ahead* at a random moment, as in *probabilistic early expiration* (XFetch), against a *cache stampede* (everyone asking the store at once), and *stale-if-error*.

### By hand

Two calls do it:

- `executor.updateLatest()`, for one executor.
- `secrets.updateLatest("prod/database")`, for every executor in use of a stored secret, by its name in the store. It returns how many it called. An operations endpoint that calls it has to be authenticated.

Without `withAutoUpdateOn`, they read the current version now; if that fails, they throw, and the executor keeps the version it has. With it, they drop the version, and the next run reads.

**To make a missing or malformed secret fail at startup,** call `updateLatest()` there on an executor without `withAutoUpdateOn`. With it, run an action that checks the secret.

**To limit calls to the store,** within a service, reads of the same secret and stage (current or previous) at the same time share one call. So a refresh by hand can join a read that started just before a rotation and get the older version; the next one asks again. Interrupting a thread that waits for a shared call doesn't end its wait.

## Errors

| Exception | What happened |
| --- | --- |
| `IllegalStateException` | The service isn't configured right, the property has no value (at `build()`), or a listener used the executor that was calling it |
| `IllegalArgumentException` | An interval or limit isn't valid, or a reference has no name after the prefix |
| `InvalidSecretFormatException`, a subclass of `SecretStoreException` | The payload doesn't fit the type: at `build()` for an inline value, when it is read for a stored one |
| `UnknownSecretException` | The store has no current version of the secret |
| The store's own | The read this run made failed |
| `SecretStoreException` | The read failed, and this run was waiting for it |
| `SecretRefreshException` | `secrets.updateLatest` failed for some executor, after trying all of them |

### What can show a secret

The built-in types' `toString` shows no value. The library's exceptions and events show the names of properties and stored secrets, so keep secret values out of names. What others make isn't covered:

- **Exceptions of your action, and of the store for the run that calls it,** reach the caller as they are, also as causes or suppressed ones. Check that they don't quote the secret, as an HTTP client's can do with a URL. For a shared failure, `SecretStoreException` names the secret, and its cause has only the class name of the original and, when it can be copied, its stack trace, which names only code unless it was set by hand.
- **Your own secret types** decide what they print.
- **The map's `toString`** masks the values, but shows the keys. `get`, `values` and `entrySet` give the values as they are.

## Listeners

- **`withUpdateListener`** is for installing the value somewhere else, such as a session signing key. It gets the first value that the executor keeps, and is called again when its content changes. With `withAutoUpdateOn`, a value is kept once an action has succeeded with it, so the first can be the previous version. If it fails, it isn't called again until the next change. Other threads may already be using the value while it runs.
- **`lifecycleListener`** on the service hears about the reads, uses and rejections of stored secrets, without values. `CountingLifecycleListener` turns them into counters for any metrics library; with Micrometer:

  ```java
  .lifecycleListener(new CountingLifecycleListener((name, tags) ->
          registry.counter("secrets." + name, "secretName", tags.get("secretName")).increment()))
  ```

Rules for both:

- They run on the thread that uses the executor, so keep them quick. Several threads can call a lifecycle listener at once.
- An exception from either never reaches the code that runs the action. An update listener's goes to `onUpdateListenerFailure` and a lifecycle listener's is logged, both without the message. The library logs with `System.Logger`, under `io.github.leanish.secretservice.SecretLifecycleListener`.
- Neither can use the executor that is calling it. Two update listeners must not use each other's executor, which can deadlock.

## Tokens for other services

```java
HmacJwtGenerator<Target> tokens = new HmacJwtGenerator<>(secrets, Map.of(Target.ORDERS, "ORDERS_JWT"));

String token = tokens.generate("web", Target.ORDERS);
```

Each call signs a token, with the subject it is given, that lasts 5 minutes. `HmacJwtGenerator.Options` changes that and adds an issuer or an audience.

**Key length.** Blank keys are refused, and so are those shorter than 64 bytes in UTF-8, the minimum of [RFC 7518](https://www.rfc-editor.org/rfc/rfc7518#section-3.2) for HS512. `Options.withMinKeyBytes` lowers that minimum: use it only for keys already in use.

**Rotation.** The generator can't know that a service rejected a token, so refresh stored keys by time or by name when they rotate. A key in the property itself needs a new generator.

## Tests

For code that only needs a secret, `secret-service-testkit` has a service over known values:

```java
SecretService secrets = TestSecretService.ofValue(new SimpleSecret("test-key"));
```

`SecretExecutors.fixedSimple("test-key")`, in the core, gives one executor without a service.

To test a rotation, use the real service over an `InMemorySecretStore`:

```java
InMemorySecretStore store = new InMemorySecretStore();
store.put("api", "{\"secret\": \"old\"}");
SecretService secrets = SecretService.builder()
        .propertySource(name -> "test:api")
        .store(store)
        .externalReferencePrefix("test:")
        .build();
SecretExecutor<SimpleSecret> key = secrets.executorBuilderFor("API_KEY", SimpleSecret.class)
        .withAutoUpdateOn(IllegalSecretException.class)
        .build();
key.run(secret -> null);                         // reads "old" and keeps it

store.rotate("api", "{\"secret\": \"new\"}");
String accepted = key.run(secret -> {
    if (!secret.getSecret().equals("new")) {
        throw new IllegalSecretException("rejected");
    }
    return secret.getSecret();
});

assertThat(accepted).isEqualTo("new");
```

`remove` deletes both versions of a secret, `failNext` makes the next read of it from the store fail, and `RecordingLifecycleListener` keeps the events.
