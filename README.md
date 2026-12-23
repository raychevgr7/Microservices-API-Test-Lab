# Microservices API Test Lab

A portfolio-oriented Java 21 and Spring Boot project for demonstrating how to test a small, realistic microservices system across REST, gRPC, Kafka and GraphQL boundaries.

## Purpose

Modern backend systems often combine several communication styles. This lab presents them in one coherent flow:

- **REST** is the public command API for placing orders.
- **gRPC** is the synchronous, internal call used to reserve stock.
- **Kafka** carries the order-status event between independently owned services.
- **GraphQL** provides flexible, client-facing reads of the notification projection.

The business domain is deliberately narrow: one order contains one product. This keeps the focus on service contracts, data ownership, integration testing, end-to-end testing and concurrency behaviour rather than domain complexity.

## Architecture

```text
Client
  |
  v
API Gateway -- JWT validation
  |                         \
  | REST                     \ GraphQL
  v                           v
Order Service              Notification Service
  |
  | gRPC ReserveInventory
  v
Inventory Service

Order Service -- OrderStatusChanged --> Kafka --> Notification Service
```

The API Gateway is the only public application entry point. Order, Inventory and Notification services stay within the internal Docker network.

## Service boundaries

| Component | Responsibility | Public protocol |
| --- | --- | --- |
| API Gateway | JWT validation and routing | REST / GraphQL |
| Order Service | Order lifecycle and Kafka event publication | REST (internal) |
| Inventory Service | Atomic stock reservation | gRPC only |
| Notification Service | Event projection and notification reads | GraphQL (internal) |

Each service owns its schema (`orders`, `inventory`, or `notifications`) and its Flyway migrations. Docker Compose uses one PostgreSQL instance solely to keep this educational demo easy to run.

## Technology stack

- Java 21 and Spring Boot 3
- Spring Cloud Gateway and Spring Security OAuth2 Resource Server
- gRPC, Protocol Buffers and generated Java stubs
- Apache Kafka for asynchronous domain events
- Spring for GraphQL
- PostgreSQL, Flyway, Docker Compose and Keycloak
- Maven, JUnit 5, Testcontainers, RestAssured and Awaitility

## Running tests

Run `mvn verify` from the repository root with Docker running. Tests use isolated Testcontainers instances and do not require or modify the Compose database. The test Docker client uses API version 1.44 and requires a compatible Docker Engine.

- Order integration tests use PostgreSQL, the actual role setup and Flyway migrations to verify idempotency and outbox recovery; their Kafka and Inventory dependencies are mocked.
- Inventory integration tests exercise the real gRPC server, generated client, PostgreSQL and concurrent reservations.
- Notification integration tests use a Kafka broker and PostgreSQL to verify event projection, duplicates, GraphQL ownership and dead-letter delivery; the GraphQL test uses a mock JWT decoder.
- Gateway and Order security tests run their Spring Security chains with signed test tokens and a local test JWKS endpoint; they do not start Keycloak.

For full Gateway end-to-end tests, run `mvn -Pe2e -pl e2e-tests verify`. These tests create a separate disposable Docker Compose project with its own data and dynamically assigned localhost ports. They require Docker Compose 2.24.4 or newer and can take several minutes. See [the test plan](e2e-tests/TEST-PLAN.md) for the scenarios and isolation details.

The E2E profile uses real Keycloak users, exercises REST and GraphQL through the Gateway, and follows order processing through gRPC, PostgreSQL and Kafka. It does not use or alter the developer's running Compose project. The cleanup watchdog supports Windows and Linux; on Linux it requires `setsid` and `kill`. Testcontainers' Ryuk must be enabled and access the same Docker daemon as Compose.

The GitHub Actions workflow runs the standard and E2E suites as separate checks on pushes and pull requests and uploads their test reports.

## End-to-end scenario

1. A client submits `POST /api/orders` through the Gateway with a JWT and an `Idempotency-Key` header. The key must contain 1–128 ASCII letters, digits, `.`, `_`, `:` or `-`.
2. Order Service saves a `PENDING` order and calls Inventory Service through gRPC.
3. Inventory Service atomically reserves stock or reports insufficient stock.
4. Order Service persists `CONFIRMED` or `REJECTED` and an outbox event in one transaction. A background publisher sends it to Kafka.
5. Notification Service consumes the event and writes a notification projection.
6. The client queries that projection through `POST /graphql` on the Gateway.

The stock reservation is based on a conditional update, which makes the concurrency invariant explicit:

```sql
UPDATE inventory.stock
SET available_quantity = available_quantity - :quantity
WHERE sku = :sku AND available_quantity >= :quantity;
```

## Deliberate v1 limits

This project intentionally omits payment, multi-line orders, centralized logging and a frontend. The outbox delivers events at least once; the notification projection handles duplicates. Failed Kafka records are retried and then sent to `order-status-changed.DLT`. If dead-letter publication fails, processing remains blocked until Kafka is available. Exactly-once delivery is not implemented.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the complete design.

## Local security setup

The repository contains no real credentials. Before starting local infrastructure, copy `.env.example` to `.env` and replace every placeholder with a unique local value. The `.env` file is ignored by Git.

```powershell
Copy-Item .env.example .env
docker compose -f infrastructure/docker-compose.yml --env-file .env up -d
```

Gateway and Keycloak bind to `127.0.0.1`; PostgreSQL and Kafka have no host port. Separate Flyway jobs use migrator roles; running services use DML-only roles. Order and Notification services also validate JWTs. The order `customerId` must match the token subject; notification reads are scoped to that subject. If Inventory is unavailable, an order can return HTTP 202 with `PENDING`; query `GET /api/orders/{id}` for its current status.

Compose is for local development: Keycloak runs in development mode and internal Kafka and gRPC traffic is unencrypted. It is not a production deployment configuration.

Each customer must use a new `Idempotency-Key` for each new order and reuse it for retries. Reusing the key with a different SKU or quantity returns HTTP 409. A retry of the same request returns the current state of the existing order. Pending reservations are retried with bounded exponential delay; permanent failures still need operator monitoring.

Outbox events are published in batches, with a separate retry schedule for each failed event. Delivery is at least once, so consumers must remain idempotent. Local Keycloak bootstrap stops after 30 failed authentication attempts by default; `KEYCLOAK_BOOTSTRAP_MAX_ATTEMPTS` can override that limit.

Kafka data is kept in the named `kafka-data` volume. The Gateway and services require the `microservices-api` token audience; the local Keycloak bootstrap configures it for the test client. To recover a dead-letter record, an operator should inspect the topic and error headers, correct the root cause or payload, and deliberately republish the corrected record to `order-status-changed`. Dead-letter records can contain customer data and need appropriate access controls and retention. Alerting and an automated replay tool are not provided.

## Repository layout

```text
contracts/
  inventory-proto/             # gRPC service contract
  order-events/                # Kafka event contract
services/
  api-gateway/
  order-service/
  inventory-service/
  notification-service/
test-support/                  # Shared Testcontainers support
e2e-tests/                     # Gateway-level scenarios
infrastructure/
  docker-compose.yml
  keycloak/
  postgres/init/
```
