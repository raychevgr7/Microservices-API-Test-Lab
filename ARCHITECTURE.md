# Architecture

## Request and event flow

```text
Client
  -> API Gateway :8080 (JWT validation)
  -> Order Service (POST /api/orders)
  -> Inventory Service (gRPC ReserveInventory)
  -> Kafka topic: order-status-changed
  -> Notification Service
Client
  -> API Gateway :8080 (/graphql)
  -> Notification Service
```

## Ownership

| Service | Owns | Writes | Reads |
| --- | --- | --- | --- |
| Order | `orders` schema | orders and order-status events | Inventory gRPC response |
| Inventory | `inventory` schema | stock through conditional update | nothing external |
| Notification | `notifications` schema | notification projections | Kafka events |

The stock reservation is atomic:

```sql
UPDATE inventory.stock
SET available_quantity = available_quantity - :quantity
WHERE sku = :sku AND available_quantity >= :quantity;
```

An update count of zero means `INSUFFICIENT_STOCK`; Order Service persists `REJECTED`, emits an event, and returns HTTP 409 with a ProblemDetail response.

## Repository layout

```text
contracts/inventory-proto       gRPC contract and generated stubs
services/api-gateway            only public HTTP entry point
services/order-service          REST order API and event publisher
services/inventory-service      internal gRPC stock API
services/notification-service   Kafka projection and GraphQL API
test-support                    shared Testcontainers support
e2e-tests                       gateway-level end-to-end tests
infrastructure                  Docker Compose, PostgreSQL and Keycloak assets
```

## Production hardening deferred from v1

Kafka publication is not protected by a transactional outbox, events have no idempotency key, and consumer retry/DLQ behavior is not yet implemented. Those concerns are explicit next steps for a production version.
