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

## Testing strategy

- Order integration tests cover the REST API, PostgreSQL and a real gRPC Inventory dependency.
- Inventory integration tests call the generated blocking gRPC stub against PostgreSQL and cover atomic stock reservation.
- Notification integration tests publish a Kafka event, wait for the projection and query GraphQL.
- Gateway E2E tests obtain a Keycloak token, create an order through the public entry point and wait until the corresponding notification is visible.
- The concurrency test asserts that 10 simultaneous requests against stock of 5 produce exactly 5 confirmations and 5 rejections, with stock never negative.

## End-to-end scenario

1. A client submits `POST /api/orders` through the Gateway with a JWT.
2. Order Service saves a `PENDING` order and calls Inventory Service through gRPC.
3. Inventory Service atomically reserves stock or reports insufficient stock.
4. Order Service persists `CONFIRMED` or `REJECTED`, then publishes `OrderStatusChanged` to Kafka.
5. Notification Service consumes the event and writes a notification projection.
6. The client queries that projection through `POST /graphql` on the Gateway.

The stock reservation is based on a conditional update, which makes the concurrency invariant explicit:

```sql
UPDATE inventory.stock
SET available_quantity = available_quantity - :quantity
WHERE sku = :sku AND available_quantity >= :quantity;
```

## Deliberate v1 limits

This project intentionally omits payment, multi-line orders, compensation, centralized logging and a frontend. Transactional outbox, Kafka retry/DLQ handling, consumer idempotency and exactly-once processing are explicit production-hardening extensions; they are not represented as solved problems in this project.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the complete design.

## Local security setup

The repository contains no real credentials. Before starting local infrastructure, copy `.env.example` to `.env` and replace every placeholder with a unique local value. The `.env` file is ignored by Git.

```powershell
Copy-Item .env.example .env
docker compose -f infrastructure/docker-compose.yml --env-file .env up -d
```

PostgreSQL and Keycloak bind to `127.0.0.1` only. Flyway uses a dedicated migrator role; each running service uses a separate role with DML-only access to its own schema. The Gateway permits unauthenticated health and info checks only; every business endpoint requires a valid JWT.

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
