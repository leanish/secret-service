# secret-service

A Java library that hands code a secret for the duration of an action, and keeps that code working while the secret is
rotated in a store such as AWS Secrets Manager.

- A configuration property holds the secret itself (local development) or a reference to a stored one. The code that
  uses it doesn't change.
- The working version stays in memory. It is refreshed when you ask for it or, if you want, after some time.
- During a rotation, the store and the service that accepts the secret may not change at the same instant. If you ask
  for it, an action whose secret was rejected runs once more with another version.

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

and the dependency in `build.gradle.kts`:

```kotlin
implementation("io.github.leanish:secret-service-core:0.1.0-SNAPSHOT")
```

With `{"username": "app", "password": "example"}` in the environment variable `DB_CREDENTIALS`:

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
itself. So with a mistake in the prefix `build()` fails, because the property isn't JSON, except for a `RawSecret`,
which takes it as it is.

The property is read when the executor is built, and the store on the first run. So building never fails because of the
store, and pointing the property to another secret needs a new executor.

`AwsSecretsManagerStore` takes a name or a full ARN, and reads the versions `AWSCURRENT` and `AWSPREVIOUS`. `create()`
uses the SDK's default region and credentials, and a call takes 10 seconds at most, retries included. To configure that,
pass your own client, with a finite timeout, and close it yourself.

For another backend, implement `SecretStore`: the current and the previous version of a secret, empty when there is
none, and an unchecked exception, without the payload, for anything else.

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

After such a failure the action runs once more, with the store's current version or, if that is the one that failed,
with the previous one. Whatever succeeds is used from then on, the previous version included, until it is rejected or
refreshed.

- **The whole action has to be safe to run twice.**
- **Throw that exception only when the secret was rejected.** A timeout or a missing permission says nothing about it.
  Only what the action throws counts, subclasses included, not its cause. Other exceptions are never retried.
- **Don't use this for decryption.** Failing to decrypt says nothing about a rotation, and the previous version could
  bring back a key that was removed on purpose.

If there is no other version, `run` throws the action's exception. If reading one failed, that exception has the failure
as a suppressed one. If the second attempt fails, `run` throws its exception, with the first one suppressed. In all of
these the rejected version is forgotten, and the next run asks the store again, unless another run has found one that
works.

## Refreshing

`refreshInterval` on the service, or `withRefreshInterval` on one executor, refreshes on the first run after that time.
It is off by default, and there is no background thread. Two calls do it by hand:

- `executor.updateLatest()`, for one executor.
- `secrets.updateLatest("prod/database")`, for every executor of a secret, by its name in the store. An operations
  endpoint that calls it has to be authenticated.

What a refresh does depends on whether the executor recovers from rotations:

| | Without `withAutoUpdateOn` | With `withAutoUpdateOn` |
| --- | --- | --- |
| `updateLatest()` | Reads the current version now. If that fails, it throws and keeps the version it has | Drops the version it has, and the next run reads |
| After the interval | Reads on the next run. If that fails, it carries on with the version it has and tries again after another interval | Drops the version it has on the next run, which reads. If that fails, runs fail until the store answers. Each one asks again, so that it recovers at once |

To make a missing or malformed secret fail at startup, call `updateLatest()` there on an executor without
`withAutoUpdateOn`. With it, run an action that checks the secret.

Within a service, reads of the same secret and stage (current or previous) at the same time share one store call.
`minRefetchInterval` also reuses an answer, even a failure, for a while after it, which limits the calls during an
outage. It applies to refreshes by hand and to recovery too, so keep it shorter than the refresh interval. It is zero by
default.

## Errors

| Exception | What happened |
| --- | --- |
| `IllegalStateException` | The service isn't configured right, the property has no value (at `build()`), or a listener used the executor that was calling it |
| `IllegalArgumentException` | An interval isn't valid, or a reference has no name after the prefix |
| `InvalidSecretFormatException`, a `SecretStoreException` | The payload doesn't fit the type: at `build()` for an inline value, when it is read for a stored one |
| `UnknownSecretException` | The store has no such secret |
| The store's own | The read this run made failed |
| `SecretStoreException` | The read failed, and this run shared or reused it |
| `SecretRefreshException` | `secrets.updateLatest` failed for some executor, after trying all of them |

### What can show a secret

The built-in types' `toString` shows no value, and the library's own exceptions and events never carry one. What others
make isn't covered:

- your action's exceptions, and the store's for the run that calls it, reach the caller as they are, also as suppressed
  ones, so check that they don't quote the secret, as an HTTP client's can do with a URL. `SecretStoreException` has
  only the class name of the store's and, when it can be copied, its stack trace, which names only code unless it was
  set by hand;
- your own secret types decide what they print;
- the map's `toString` masks the values, but `get`, `values` and `entrySet` give them as they are.

## Listeners

- `withUpdateListener` is for installing the value somewhere else, such as a session signing key. It gets the first
  value and each different one after it.
- `lifecycleListener` on the service gets every fetch and use, without values. `CountingLifecycleListener` turns them
  into counters for any metrics library; with Micrometer:

  ```java
  .lifecycleListener(new CountingLifecycleListener((name, tags) ->
          registry.counter("secrets." + name, "secretName", tags.get("secretName")).increment()))
  ```

They run on the thread that uses the executor, so keep them quick. An exception from either never reaches the code that
runs the action. An update listener's goes to `onUpdateListenerFailure` and a lifecycle listener's is logged, both
without the message. Neither listener can use the executor that is calling it.

## Tokens for other services

```java
HmacJwtGenerator<Target> tokens = new HmacJwtGenerator<>(secrets, Map.of(Target.ORDERS, "ORDERS_JWT"));

String token = tokens.generate("web", Target.ORDERS);
```

Each call signs a new token, with the subject it is given, that lasts 5 minutes. `HmacJwtGenerator.Options` changes that
and adds an issuer or an audience. Keys shorter than 64 bytes are refused, as
[RFC 7518](https://www.rfc-editor.org/rfc/rfc7518#section-3.2) requires for HS512. `Options.withMinKeyBytes` lowers
that: use it only for keys already in use.

The generator can't know that a service rejected a token, so refresh its keys by time or by name when they rotate.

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

`remove` deletes a secret, `failNext` makes its next read fail, and `RecordingLifecycleListener` keeps the events.

## Development

`./gradlew check`, with JDK 25, runs the tests, Checkstyle, Spotless and the coverage check. The integration tests of
`secret-service-aws` start LocalStack, so they need Docker. `./gradlew pitest` runs mutation testing, which CI requires.

## License

[MIT](LICENSE)
