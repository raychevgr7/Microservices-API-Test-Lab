# Microservices API Test Lab

A compact Java 21 / Spring Boot portfolio project demonstrating realistic integration and end-to-end testing across REST, gRPC, Kafka and GraphQL service boundaries.

## The scenario

A client submits a one-line order through the API Gateway. The Order Service calls Inventory synchronously over gRPC. It records a `CONFIRMED` or `REJECTED` order and publishes an `OrderStatusChanged` event. Notification Service consumes that event and exposes notifications through GraphQL.

The E2E suite will exercise the public Gateway with a Keycloak-issued JWT, verify eventual consistency, and include a ten-request / five-item concurrency case.

## Service boundaries

| Component | Responsibility | Public protocol |
| --- | --- | --- |
| API Gateway | JWT validation and routing | REST / GraphQL |
| Order Service | Order lifecycle and Kafka event publication | REST (internal) |
| Inventory Service | Atomic stock reservation | gRPC only |
| Notification Service | Event projection and notification reads | GraphQL (internal) |

Each service owns its schema (`orders`, `inventory`, or `notifications`) and its Flyway migrations. Docker Compose uses one PostgreSQL instance solely to keep this educational demo easy to run.

## Planned verification

- Integration tests use real PostgreSQL, Kafka and gRPC dependencies through Testcontainers.
- E2E tests run through the Gateway and wait for the notification projection with Awaitility.
- The concurrency test asserts that 10 simultaneous reservations against stock 5 produce exactly 5 confirmations and never negative stock.

## Deliberate v1 limits

This project intentionally omits payment, multi-line orders, compensation, a transactional outbox, idempotency keys, Kafka retry/DLQ handling, exactly-once processing, centralized logging and a frontend. Those are documented production-hardening follow-ups rather than hidden omissions.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the complete design.

## Local security setup

The repository contains no real credentials. Before starting local infrastructure, copy `.env.example` to `.env` and replace every placeholder with a unique local value. The `.env` file is ignored by Git.

```powershell
Copy-Item .env.example .env
docker compose -f infrastructure/docker-compose.yml --env-file .env up -d
```

PostgreSQL and Keycloak bind to `127.0.0.1` only. Flyway uses a dedicated migrator role; each running service uses a separate role with DML-only access to its own schema. The Gateway permits unauthenticated health and info checks only; every business endpoint requires a valid JWT.

## Current implementation state

The repository includes the runnable service skeleton, Flyway-owned schemas, the generated gRPC contract, the atomic inventory reservation endpoint, the order REST endpoint, Kafka event projection and GraphQL schema. The next implementation slice is the Testcontainers integration suite and Compose service images, followed by Gateway E2E coverage.
