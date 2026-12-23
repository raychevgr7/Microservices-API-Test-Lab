# API and end-to-end test plan

Run the existing unit and integration tests with `mvn verify`. They cover, among other things, direct gRPC requests, inventory concurrency, Kafka delivery and the individual services' security configuration.

Run the Gateway end-to-end tests with `mvn -Pe2e -pl e2e-tests verify`. They build and start a separate Docker Compose project with its own PostgreSQL, Kafka, Keycloak and application containers. Ports are assigned dynamically on localhost; credentials and data are created for the test run. The test removes its own Compose containers, volumes and locally built image tags afterwards. Docker with Compose 2.24.4 or newer is required. The cleanup watchdog supports Windows and Linux; Linux also requires `setsid` and `kill`. Testcontainers' Ryuk must be enabled and able to access the same Docker daemon as Compose. A separate watchdog stops Compose and cleans the project if the test JVM terminates unexpectedly; Ryuk provides an additional cleanup mechanism.

| Scenario | Verification |
| --- | --- |
| Successful order | HTTP status and JSON fields, GET order, then the matching GraphQL notification |
| Repeated request | Same order ID, one reservation and one stock deduction |
| Reused key with changed request | HTTP 409 and no additional stock deduction |
| Insufficient stock | HTTP 409 problem body, rejected order and rejected notification |
| Invalid requests | HTTP 400 for invalid quantity or idempotency key |
| Authentication and ownership | Missing token is rejected; two real Keycloak users cannot create orders or read each other's orders and notifications |
| Unexpected JVM termination | Interrupt Compose during startup and after resource creation; verify test resources and temporary diagnostics are removed while an unrelated volume remains |
| Process diagnostics | Stream Compose startup logs; retain bounded diagnostics for short commands and report oversized output or read errors |

Each order uses a unique seeded SKU. Notifications are checked with a bounded wait because Kafka processing is asynchronous. The suite uses real Keycloak, gRPC, Kafka and PostgreSQL; it does not depend on the user's existing Compose project or `.env`.

GitHub Actions runs the unit/integration and E2E suites in separate jobs on each push and pull request. Each job uploads its test reports, including when a test fails.
