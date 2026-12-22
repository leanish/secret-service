# secret-service

A Java library that hands code a secret for the duration of an action, and keeps that code working while the secret is
rotated in an external store such as AWS Secrets Manager.

- A configuration property holds the secret itself (local development) or a reference to a stored one. The code that uses
  it doesn't change.
- The working version stays in memory. When the remote side rejects it, the action can run once more with another version.
- Values are parsed into types whose `toString` shows nothing, and the library's own exceptions and events never carry them.
  What others make isn't covered: your action's exceptions, and the store's for the run that calls it, reach the caller as
  they are, also as suppressed ones, and your own secret types decide what they print. Runs that share or reuse a failed
  read get a `SecretStoreException` instead, with only the class name of the store's and, when it can be copied, its stack
  trace, which names only code unless it was set by hand.

It only reads secrets. Creating and rotating them is up to the store, and what the action does with the value is up to the
caller: the library can't stop an action from copying it.

## Modules

| Artifact (`io.github.leanish:…`) | What it has |
| --- | --- |
| `secret-service-core` | The API, the executors, inline values, `SecretStore` for other backends |
| `secret-service-aws` | `AwsSecretsManagerStore` |
| `secret-service-jwt` | `HmacJwtGenerator`: HS512 tokens for calling other services |
| `secret-service-testkit` | An in-memory store, a recording listener, and a `SecretService` over known values |

They need Java 21. Nothing is released yet.

## Usage

Create one service per application:

```java
AwsSecretsManagerStore store = AwsSecretsManagerStore.create();    // close it when the application stops
SecretService secrets = SecretService.builder()
        .propertySource(name -> config.get(name))                  // returns null when there is no such property
        .store(store)
        .externalReferencePrefix("aws-secret:")
        .build();
```

A property then holds either a reference (`aws-secret:prod/orders/api-key`) or the secret's JSON
(`{"secret": "local-key"}`). Build an executor once, where the secret is needed, and call `run` for each use:

```java
SecretExecutor<SimpleSecret> apiKey = secrets.executorBuilderFor("orders.api-key", SimpleSecret.class).build();

Response response = apiKey.run(key -> client.call(key.getSecret(), request));
```

Don't build an executor per request, and don't keep the value outside the action: a copy isn't refreshed.

### Secret types

| Type | JSON |
| --- | --- |
| `SimpleSecret` | `{"secret": "…"}` |
| `CredentialsSecret` | `{"username": "…", "password": "…"}` |
| `JwtSecret` | `{"JWT_SECRET": "…"}` |
| `Map<String, String>` | any object of strings; `executorBuilderFor(property)` without a type |
| `RawSecret` | anything, not parsed |
| your own class | an object Jackson can bind, with snake_case names |

Except for `RawSecret`, a payload has to be one JSON object without repeated keys, and the built-in types' values have to
be strings. The map has all the keys, and the other types ignore those they don't know. A payload that doesn't fit fails
with `InvalidSecretFormatException`: at `build()` for an inline value, on first use for a stored one.

### Recovering from a rotation

Name the exception that means "this secret was rejected":

```java
SecretExecutor<CredentialsSecret> login = secrets.executorBuilderFor("orders.login", CredentialsSecret.class)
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

After such a failure the action runs once more, with the store's current version or, if that is the one that failed, with
the previous one. So it has to be safe to run twice. Whatever succeeds is used from then on. Other exceptions are never
retried.

Don't use this for decryption: failing to decrypt says nothing about a rotation, and the previous version could bring back
a key that was removed on purpose.

### Refreshing

An executor without `withAutoUpdateOn` keeps its version until it is refreshed:

- `executor.updateLatest()` reads the current version now. Calling it at startup makes a missing or malformed secret fail
  there. With `withAutoUpdateOn` it only drops the held version, and the next run reads.
- `secrets.updateLatest("prod/orders/api-key")` does the same for every executor of a secret, by its name in the store.
  Put it behind an authenticated operations endpoint.
- `refreshInterval` on the service, or `withRefreshInterval` on one executor, refreshes on the first run after that time.
  It is off by default, and there is no background thread.

  If the store fails then, an executor without `withAutoUpdateOn` carries on with the version it has and tries again after
  another interval. One with it has already dropped its version, so its runs fail until the store answers. Each of them
  asks again, so that it recovers at once.

Within a service, reads of the same secret and stage (current or previous) at the same time share one store call.
`minRefetchInterval` also reuses an answer, even a failure, for a while after it, which limits the calls during an outage.
It is zero by default.

### Listeners

- `withUpdateListener` is for installing the value somewhere else, such as a session signing key. It gets the first value
  and each different one after it.
- `lifecycleListener` on the service gets every fetch and use, without values. `CountingLifecycleListener` turns them into
  counters for any metrics library; with Micrometer:

  ```java
  .lifecycleListener(new CountingLifecycleListener((name, tags) ->
          registry.counter("secrets." + name, "secretName", tags.get("secretName")).increment()))
  ```

An exception from either never reaches the code that runs the action. An update listener's goes to
`onUpdateListenerFailure` and a lifecycle listener's is logged, both without the message. Neither listener can use the
executor that is calling it.

### Tokens for other services

```java
HmacJwtGenerator<Target> tokens = new HmacJwtGenerator<>(secrets, Map.of(Target.ORDERS, "orders.jwt"));

String token = tokens.generate("web", Target.ORDERS);
```

Tokens last 5 minutes. Keys shorter than 64 bytes are refused, as [RFC 7518](https://www.rfc-editor.org/rfc/rfc7518#section-3.2)
requires for HS512; `Options.withMinKeyBytes` lowers that for keys already in use.

### Tests

```java
SecretService secrets = TestSecretService.ofValue(new SimpleSecret("test-key"));
```

To test a rotation, use the real service over an `InMemorySecretStore` and its `rotate`.
`SecretExecutors.fixedSimple("test-key")` gives one executor without a service.

## Development

`./gradlew check` runs the tests, Checkstyle, Spotless and the coverage check. The integration tests of
`secret-service-aws` start LocalStack, so they need Docker. `./gradlew pitest` runs mutation testing, which CI requires.

## License

[MIT](LICENSE)
