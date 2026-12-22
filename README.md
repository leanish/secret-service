# secret-service

A Java library that hands code a secret for the duration of an action, and keeps that code working while the secret is
rotated in a store such as AWS Secrets Manager.

- A configuration property holds the secret itself (local development) or a reference to a stored one. The code that
  uses it doesn't change.
- The working version stays in memory. It is refreshed when you ask for it or, if you want, after some time.
- During a rotation, the store and the service that accepts the secret may not change at the same instant. If you ask
  for it, an action whose secret was rejected runs once more with another version, if there is one.

It only reads secrets. Creating and rotating them is up to the store.

## Getting started

| Artifact (`io.github.leanish:…`) | What it has |
| --- | --- |
| `secret-service-core` | The API, the executors, inline values, `SecretStore` for other backends |
| `secret-service-aws` | `AwsSecretsManagerStore` |
| `secret-service-jwt` | `HmacJwtGenerator`: HS512 tokens for calling other services |
| `secret-service-testkit` | An in-memory store, a recording listener, and a `SecretService` over known values |

They need Java 21. Nothing is released yet. Until then, a Gradle build can use a checkout next to it, which needs JDK 25
to compile, with this in `settings.gradle.kts`:

```kotlin
includeBuild("../secret-service")
```

and, with `mavenCentral()` among the repositories, the dependency in `build.gradle.kts`:

```kotlin
implementation("io.github.leanish:secret-service-core:0.1.0-SNAPSHOT")
```

The examples below also need the artifact they use from the table, and whatever else they show, such as a JDBC driver or
Micrometer. With `{"username": "app", "password": "example"}` in the environment variable `DB_CREDENTIALS`:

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

Create one service per application, and build each executor once, where the secret is needed. `run` calls the action on
the same thread, returns what it returns and throws what it throws. Don't keep the value outside the action: a copy
isn't refreshed, and the library can't stop an action from making one. Services and executors are safe to share between
threads.

## Reading from a store

```java
AwsSecretsManagerStore store = AwsSecretsManagerStore.create();    // close it when the application stops
SecretService secrets = SecretService.builder()
        .propertySource(System::getenv)
        .store(store)
        .externalReferencePrefix("aws-secret:")
        .refreshInterval(Duration.ofMinutes(10))
        .build();
```

A property that starts with the prefix is a reference: with `DB_CREDENTIALS` set to `aws-secret:prod/database`, the same
`Database` uses the stored secret `prod/database`, whose value has the same format. Any other value is the secret
itself.

What follows the prefix is sent to the store as a name, so choose a prefix that no secret in a property can start with;
only a `RawSecret` could. The other way round, a reference with a mistake in its prefix is read as the secret: a
`RawSecret` takes it, and the other types fail at `build()` because it isn't JSON.

The property is read when the executor is built. A secret in the property itself is parsed then, and never changes for
that executor. A stored one is read on the first run, or before it by a refresh by hand if the executor has no
`withAutoUpdateOn`, so building never fails because of the store. A change to the property needs a new executor.

`AwsSecretsManagerStore` takes a name or a full ARN, and reads the versions `AWSCURRENT` and `AWSPREVIOUS`. `create()`
uses the SDK's default region and credentials, and gives each
call 10 seconds, retries included. The secret has to be text (`SecretString`). To configure the client, pass your own,
with a finite timeout, and close it yourself.

For another backend, implement `SecretStore`: the current and the previous version of a secret, empty when there is
none, and an unchecked exception, without the payload, for anything else. It has to be safe for concurrent use.

### Secret types

| Type | JSON |
| --- | --- |
| `SimpleSecret` | `{"secret": "…"}` |
| `CredentialsSecret` | `{"username": "…", "password": "…"}` |
| `JwtSecret` | `{"JWT_SECRET": "…"}` |
| `Map<String, String>` | any object of strings; `executorBuilderFor(property)` without a type |
| `RawSecret` | anything, not parsed, such as a key stored as plain text |
| your own class | an object Jackson can bind, with snake_case names |

Except for `RawSecret`, a payload has to be one JSON object without repeated keys, and the built-in types' values have
to be strings. The map has all the keys, and the other types ignore those they don't know.

Concurrent actions share one instance of your own class, so make it immutable. Check its fields in its constructor,
because a missing one may arrive as null, and mask its `toString` with `SecretMask`.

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

After such a failure of a stored secret the action can run once more: with the version another run has found meanwhile,
if there is one, or else with the store's current version or, only if that is the one that failed, with a different
previous one. The version that succeeds is normally used from then on, the previous one included, until it is rejected
or refreshed; a refresh during the retry wins over it.

- **The whole action has to be safe to run twice.**
- **Throw that exception only when the secret was rejected.** A timeout or a missing permission says nothing about it.
  Only what the action throws counts, subclasses included, not its cause. Other exceptions are never retried.
- **Don't use this for decryption.** Failing to decrypt says nothing about a rotation, and the previous version could
  bring back a key that was removed on purpose.

If there is no version to try, or the secret is in the property itself, `run` throws the action's exception. If reading
one failed, that exception has the failure as a suppressed one. If the second attempt fails, `run` throws its exception,
with the first one suppressed. In all of these the rejected version of a stored secret is forgotten, and the next run
asks for the current one again (within `minRefetchInterval`, it can get the same answer), unless another run has found
one that works.

## Refreshing

`refreshInterval` on the service, or `withRefreshInterval` on one executor, refreshes a stored secret on the first run
after that time since the current version was last read. It is off by default, and there is no background thread. Two
calls do it by hand:

- `executor.updateLatest()`, for one executor.
- `secrets.updateLatest("prod/database")`, for every executor in use of a stored secret, by its name in the store. It
  returns how many. An operations endpoint that calls it has to be authenticated.

What a refresh does depends on whether the executor recovers from rotations:

| | Without `withAutoUpdateOn` | With `withAutoUpdateOn` |
| --- | --- | --- |
| `updateLatest()` | Reads the current version now. If that fails, it throws and keeps the version it has | Drops the version it has, and the next run reads |
| After the interval | Reads on the next run. If that fails, it carries on with the version it has and tries again after another interval | Drops the version it has on the next run, which reads. If that fails, runs fail until the store answers, and each one asks again |

To make a missing or malformed secret fail at startup, call `updateLatest()` there on an executor without
`withAutoUpdateOn`. With it, run an action that checks the secret.

Within a service, reads of the same secret and stage (current or previous) at the same time share one store call.
`minRefetchInterval` also reuses an answer, even a failure or that there is no such secret, for a while after it, which
limits the calls during an outage. It applies to refreshes by hand and to recovery too, which can then get an answer
from before a rotation, so keep it shorter than the refresh interval. It is zero by default.

## Errors

| Exception | What happened |
| --- | --- |
| `IllegalStateException` | The service isn't configured right, the property has no value (at `build()`), or a listener used the executor that was calling it |
| `IllegalArgumentException` | An interval isn't valid, or a reference has no name after the prefix |
| `InvalidSecretFormatException`, a `SecretStoreException` | The payload doesn't fit the type: at `build()` for an inline value, when it is read for a stored one |
| `UnknownSecretException` | The store has no current version of the secret |
| The store's own | The read this run made failed |
| `SecretStoreException` | The read failed, and this run shared or reused it |
| `SecretRefreshException` | `secrets.updateLatest` failed for some executor, after trying all of them |

### What can show a secret

The built-in types' `toString` shows no value. The library's exceptions and events do show the names of properties and
stored secrets, so keep secret values out of names. What others make isn't covered:

- your action's exceptions, and the store's for the run that calls it, reach the caller as they are, also as causes or
  suppressed ones, so check that they don't quote the secret, as an HTTP client's can do with a URL.
  `SecretStoreException` has only the class name of the store's and, when it can be copied, its stack trace, which names
  only code unless it was set by hand;
- your own secret types decide what they print;
- the map's `toString` masks the values, but shows the keys, and `get`, `values` and `entrySet` give the values as they
  are.

## Listeners

- `withUpdateListener` is for installing the value somewhere else, such as a session signing key. It gets the first
  value and is called again when its content changes. If it fails, it isn't called again until the next change. Other
  threads may already be using the value while it runs.
- `lifecycleListener` on the service hears about the reads, uses and rejections of stored secrets, without values.
  `CountingLifecycleListener` turns them into counters for any metrics library; with Micrometer:

  ```java
  .lifecycleListener(new CountingLifecycleListener((name, tags) ->
          registry.counter("secrets." + name, "secretName", tags.get("secretName")).increment()))
  ```

They run on the thread that uses the executor, so keep them quick. A lifecycle listener can be called by several threads
at once. An exception from either never reaches the code that runs the action. An update listener's goes to
`onUpdateListenerFailure` and a lifecycle listener's is logged, both without the message. Neither listener can use the
executor that is calling it, and two update listeners must not use each other's executor, which can deadlock.

## Tokens for other services

```java
HmacJwtGenerator<Target> tokens = new HmacJwtGenerator<>(secrets, Map.of(Target.ORDERS, "ORDERS_JWT"));

String token = tokens.generate("web", Target.ORDERS);
```

Each call signs a token, with the subject it is given, that lasts 5 minutes. `HmacJwtGenerator.Options` changes that
and adds an issuer or an audience. Blank keys are refused, and so
are those shorter than 64 bytes in UTF-8, the minimum of
[RFC 7518](https://www.rfc-editor.org/rfc/rfc7518#section-3.2) for HS512. `Options.withMinKeyBytes` lowers that minimum:
use it only for keys already in use.

The generator can't know that a service rejected a token, so refresh stored keys by time or by name when they rotate. A
key in the property itself needs a new generator.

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

`remove` deletes both versions of a secret, `failNext` makes the next read of it from the store fail, and
`RecordingLifecycleListener` keeps the events.

## Development

`./gradlew check`, with JDK 25, runs the tests, Checkstyle, Spotless and the coverage check. The integration tests of
`secret-service-aws` start LocalStack, so they need Docker. `./gradlew pitest` runs mutation testing, which CI requires.

## License

[MIT](LICENSE)
