package dev.georgi.portfolio.order;

import java.time.Instant;
import java.util.UUID;

public record OrderResponse(UUID id, String customerId, String sku, int quantity, String status, Instant createdAt) {
}
