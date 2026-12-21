package dev.georgi.portfolio.order;

import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class OrderRepository {
    private final JdbcTemplate jdbcTemplate;

    OrderRepository(JdbcTemplate jdbcTemplate) { this.jdbcTemplate = jdbcTemplate; }

    void insert(UUID id, CreateOrderRequest request, String status, Instant createdAt) {
        jdbcTemplate.update("INSERT INTO orders (id, customer_id, sku, quantity, status, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                id, request.customerId(), request.sku(), request.quantity(), status, createdAt);
    }

    void updateStatus(UUID id, String status) {
        jdbcTemplate.update("UPDATE orders SET status = ? WHERE id = ?", status, id);
    }
}
