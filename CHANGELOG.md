# Changelog

All notable changes to this project are documented in this file.

## Unreleased

### Added
- `secret-service-core`: executors that run an action with an inline or stored secret, recover from a rotation, refresh by
  hand, by secret name or by time, and report to update and lifecycle listeners.
- `secret-service-aws`: a store that reads AWS Secrets Manager.
- `secret-service-jwt`: HS512 tokens signed with a stored or inline key.
- `secret-service-testkit`: test doubles for code that uses the library.
