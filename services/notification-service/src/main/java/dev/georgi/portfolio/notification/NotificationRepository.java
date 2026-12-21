package dev.georgi.portfolio.notification;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
class NotificationRepository {
    private final JdbcTemplate jdbcTemplate;

    NotificationRepository(JdbcTemplate jdbcTemplate) { this.jdbcTemplate = jdbcTemplate; }

    void insert(Notification notification) {
        jdbcTemplate.update("""
                INSERT INTO notification (id, order_id, customer_id, type, message, created_at)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (order_id, type) DO NOTHING
                """, notification.id(), notification.orderId(), notification.customerId(), notification.type(),
                notification.message(), Timestamp.from(notification.createdAt()));
    }

    List<Notification> findByCustomerId(String customerId) {
        return jdbcTemplate.query("SELECT * FROM notification WHERE customer_id = ? ORDER BY created_at", mapper, customerId);
    }

    List<Notification> findByOrderIdAndCustomerId(UUID orderId, String customerId) {
        return jdbcTemplate.query("SELECT * FROM notification WHERE order_id = ? AND customer_id = ? ORDER BY created_at", mapper, orderId, customerId);
    }

    private final RowMapper<Notification> mapper = this::map;

    private Notification map(ResultSet rs, int ignored) throws SQLException {
        return new Notification(
                rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class), rs.getString("customer_id"),
                rs.getString("type"), rs.getString("message"), rs.getTimestamp("created_at").toInstant());
    }
}
