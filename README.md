# secret-service

**Your secret rotates. Your code keeps working.**

A Java library that lends your code a secret for one action. If the other side rejects it because it was rotated, the
library looks for another version and, if there is one, runs the action once more. So the action must be safe to repeat.

```java
SecretExecutor<SimpleSecret> apiKey = secrets.executorBuilderFor("orders.api-key", SimpleSecret.class)
        .withAutoUpdateOn(IllegalSecretException.class)   // throw it when the secret is rejected
        .build();

Response response = apiKey.run(key -> client.call(key.getSecret(), request));
```

## Why use it

- **Rotation without a restart.** Name the exception that means "rejected". The retry normally uses the store's current
  version or, if that one just failed, the previous one.
- **Same code on your laptop and in production.** A property holds the secret itself, or a reference to a stored one.
- **Keeps going when the store is down.** A run reads a value again when it is 5 minutes old, and while the store fails
  the old one is still used until it is an hour old. The log says so. [You can change that or turn it off](docs/reference.md#by-time).
- **Few calls to the store.** The working version stays in memory, and simultaneous reads of the same secret share one call.
- **Harder to leak.** The built-in types hide their value in `toString`, and the library's own exceptions and events never
  carry a value.

## Set it up once

```java
AwsSecretsManagerStore store = AwsSecretsManagerStore.create();    // close it when the application stops
SecretService secrets = SecretService.builder()
        .propertySource(name -> config.get(name))                  // returns null when there is no such property
        .store(store)
        .externalReferencePrefix("aws-secret:")
        .build();
```

`orders.api-key` then holds a reference, `aws-secret:prod/orders/api-key`, or on your laptop the secret itself,
`{"secret": "local-key"}`. Only a stored secret can be retried. Build each executor once, not per request.

## Know the limits

- Throw that exception only when the secret was rejected, never for a timeout or a missing permission.
- Don't keep the secret outside the action: a copy isn't refreshed.
- Don't use the automatic retry for decryption. It could bring back a key you removed on purpose.
- It only reads secrets. Your store creates and rotates them.
- Your own code can still leak: exceptions from your action or the store reach the caller as they are.

## Modules

| Artifact (`io.github.leanish:…`) | What you get |
| --- | --- |
| `secret-service-core` | The API, and `SecretStore` to plug in another backend |
| `secret-service-aws` | AWS Secrets Manager |
| `secret-service-jwt` | Short-lived HS512 tokens for calling other services |
| `secret-service-testkit` | An in-memory store you can `rotate` in a test |

**Status:** needs Java 21. Nothing is released yet. Until then,
[build it from a checkout](docs/reference.md#getting-started).

## Go deeper

[Reference](docs/reference.md): [stores](docs/reference.md#reading-from-a-store), [secret types](docs/reference.md#secret-types),
[rotation](docs/reference.md#recovering-from-a-rotation), [refreshing](docs/reference.md#refreshing), [errors](docs/reference.md#errors),
[metrics](docs/reference.md#listeners), [JWTs](docs/reference.md#tokens-for-other-services) and
[tests](docs/reference.md#tests).

**Contributing:** with JDK 25, `./gradlew check` (needs Docker), then `./gradlew pitest`.

[MIT](LICENSE)
