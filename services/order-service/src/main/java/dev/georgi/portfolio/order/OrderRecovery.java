package dev.georgi.portfolio.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.georgi.portfolio.events.OrderStatusChanged;
import dev.georgi.portfolio.inventory.v1.InventoryServiceGrpc;
import dev.georgi.portfolio.inventory.v1.ReservationStatus;
import dev.georgi.portfolio.inventory.v1.ReserveInventoryRequest;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class OrderRecovery {
    private static final Logger log = LoggerFactory.getLogger(OrderRecovery.class);
    private final JdbcTemplate jdbc;
    private final InventoryServiceGrpc.InventoryServiceBlockingStub inventory;
    private final KafkaTemplate<String, OrderStatusChanged> kafka;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;

    OrderRecovery(JdbcTemplate jdbc, InventoryServiceGrpc.InventoryServiceBlockingStub inventory,
                  KafkaTemplate<String, OrderStatusChanged> kafka, TransactionTemplate transactions, ObjectMapper json) {
        this.jdbc = jdbc; this.inventory = inventory; this.kafka = kafka; this.transactions = transactions; this.json = json;
    }

    OrderResponse process(UUID id) {
        var rows = jdbc.query("SELECT id, customer_id, sku, quantity, status, created_at FROM orders WHERE id = ? FOR UPDATE SKIP LOCKED",
                (rs, n) -> new OrderResponse(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getInt(4), rs.getString(5), rs.getTimestamp(6).toInstant()), id);
        if (rows.isEmpty()) return null;
        var order = rows.get(0);
        if (!"PENDING".equals(order.status())) return order;
        var result = inventory.withDeadlineAfter(5, TimeUnit.SECONDS).reserveInventory(ReserveInventoryRequest.newBuilder()
                .setReservationId(id.toString()).setSku(order.sku()).setQuantity(order.quantity()).build());
        if (result.getStatus() != ReservationStatus.RESERVED && result.getStatus() != ReservationStatus.INSUFFICIENT_STOCK)
            throw new IllegalStateException("Unexpected inventory response");
        String status = result.getStatus() == ReservationStatus.RESERVED ? "CONFIRMED" : "REJECTED";
        jdbc.update("UPDATE orders SET status = ? WHERE id = ?", status, id);
        try {
            var event = new OrderStatusChanged(id, order.customerId(), order.sku(), order.quantity(), status, Instant.now());
            jdbc.update("INSERT INTO outbox(order_id, payload) VALUES (?, ?)", id, json.writeValueAsString(event));
        } catch (Exception e) { throw new IllegalStateException("Cannot write outbox event", e); }
        return new OrderResponse(id, order.customerId(), order.sku(), order.quantity(), status, order.createdAt());
    }

    @Scheduled(fixedDelayString = "${orders.retry-delay-ms:5000}")
    void retryPending() {
        for (UUID id : jdbc.queryForList("SELECT id FROM orders WHERE status = 'PENDING' AND next_retry_at <= CURRENT_TIMESTAMP ORDER BY next_retry_at, created_at LIMIT 10", UUID.class)) {
            try { transactions.executeWithoutResult(tx -> process(id)); }
            catch (RuntimeException e) { log.warn("Could not process pending order {}", id, e); defer(id); }
        }
    }

    void defer(UUID id) {
        jdbc.update("UPDATE orders SET retry_count = retry_count + 1, next_retry_at = CURRENT_TIMESTAMP + (LEAST(300, 5 * power(2, LEAST(retry_count, 6))) * INTERVAL '1 second') WHERE id = ? AND status = 'PENDING'", id);
    }

    @Scheduled(fixedDelayString = "${orders.outbox-delay-ms:2000}")
    void publishOutbox() {
        try {
            for (int i = 0; i < 10; i++) {
                Boolean processed = transactions.execute(tx -> publishNextOutbox());
                if (!Boolean.TRUE.equals(processed)) break;
            }
        } catch (RuntimeException e) { log.warn("Outbox event will be retried", e); }
    }

    private boolean publishNextOutbox() {
        var rows = jdbc.query("SELECT order_id, payload FROM outbox WHERE published_at IS NULL AND next_retry_at <= CURRENT_TIMESTAMP ORDER BY next_retry_at, order_id FOR UPDATE SKIP LOCKED LIMIT 1",
                (rs, n) -> new Outbox(rs.getObject(1, UUID.class), rs.getString(2)));
        if (rows.isEmpty()) return false;
        var row = rows.get(0);
        try {
            kafka.send(OrderApplicationService.TOPIC, row.id().toString(), json.readValue(row.payload(), OrderStatusChanged.class)).get(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Outbox interrupted", e);
        } catch (Exception e) {
            log.warn("Outbox event for order {} failed ({}); scheduling retry", row.id(), e.getClass().getSimpleName());
            jdbc.update("UPDATE outbox SET retry_count = retry_count + 1, next_retry_at = clock_timestamp() + (LEAST(300, 5 * power(2, LEAST(retry_count, 6))) * INTERVAL '1 second') WHERE order_id = ? AND published_at IS NULL", row.id());
            return true;
        }
        jdbc.update("UPDATE outbox SET published_at = CURRENT_TIMESTAMP WHERE order_id = ?", row.id());
        return true;
    }
    private record Outbox(UUID id, String payload) {}
}
