package dev.georgi.portfolio.order;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class OrderRepository {
    private final JdbcTemplate jdbcTemplate;

    OrderRepository(JdbcTemplate jdbcTemplate) { this.jdbcTemplate = jdbcTemplate; }

    boolean insert(UUID id, CreateOrderRequest request, String idempotencyKey, Instant createdAt) {
        return jdbcTemplate.update("INSERT INTO orders (id, customer_id, sku, quantity, status, created_at, idempotency_key) VALUES (?, ?, ?, ?, 'PENDING', ?, ?) ON CONFLICT (customer_id, idempotency_key) DO NOTHING",
                id, request.customerId(), request.sku(), request.quantity(), Timestamp.from(createdAt), idempotencyKey) == 1;
    }

    OrderResponse findByKey(String customerId, String key) {
        return jdbcTemplate.queryForObject("SELECT id, customer_id, sku, quantity, status, created_at FROM orders WHERE customer_id = ? AND idempotency_key = ?",
                (rs, row) -> new OrderResponse(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5), rs.getTimestamp(6).toInstant()), customerId, key);
    }

    void updateStatus(UUID id, String status) {
        jdbcTemplate.update("UPDATE orders SET status = ? WHERE id = ?", status, id);
    }

    Optional<OrderResponse> findOwned(UUID id, String customerId) {
        return jdbcTemplate.query("SELECT id, customer_id, sku, quantity, status, created_at FROM orders WHERE id = ? AND customer_id = ?",
                (rs, row) -> new OrderResponse(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getInt(4), rs.getString(5), rs.getTimestamp(6).toInstant()), id, customerId).stream().findFirst();
    }
}
