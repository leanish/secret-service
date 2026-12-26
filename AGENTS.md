# AGENTS

A Java library that runs code with a secret and keeps it working while the secret rotates. The README and
`docs/reference.md` describe the modules and their behavior.

## Commands
- `./gradlew check`: tests, Checkstyle, Spotless and coverage, on JDK 25. Run it after each change.
- `./gradlew test -PsecretService.testRuntimeJdkVersion=21`: the tests on the oldest supported Java.
- `./gradlew pitest`: mutation testing, with a 95 % threshold. Required in CI.

The integration tests (tag `integration`, in `secret-service-aws`) need Docker.

## Conventions
- The library targets Java 21. Build conventions come from `io.github.leanish.java-conventions`.
- `secret-service-core` depends on Jackson and nothing else. Each integration has its own module.
- Never put a secret or a payload in an exception, a log, an event or a `toString`. Wrap exceptions that may quote one in
  `RedactedException`.
- `SecretCache` holds an executor's version and refreshes it. `PlainSecretExecutor` and `RotationAwareSecretExecutor` run the
  actions with it, and only the second one knows about rejections.
- Change what the cache holds only under the executor's lock, and never run an action while holding it. Read the store
  outside it, so a slow store doesn't stop the runs that have a version. Only `updateLatest()` without rotation recovery
  reads under it.
- Taking a version past its interval is only for a store that fails, never for one that is slow.
- Tests use AssertJ, invented values, and the test kit instead of mocks. Concurrency tests order threads with latches, not
  with sleeps.
- JSpecify and NullAway handle nullability; check nulls only where callers pass them in.

## Versions and releases
- Between releases `main` carries the next version with `-SNAPSHOT`, in the root `build.gradle.kts`. Only release and
  version-only PRs change it.
