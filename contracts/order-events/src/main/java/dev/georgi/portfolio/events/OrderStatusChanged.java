package dev.georgi.portfolio.events;

import java.time.Instant;
import java.util.UUID;

public record OrderStatusChanged(
        UUID orderId,
        String customerId,
        String sku,
        int quantity,
        String status,
        Instant occurredAt) {
}
