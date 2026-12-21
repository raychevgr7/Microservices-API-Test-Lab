package dev.georgi.portfolio.notification;

import java.time.Instant;
import java.util.UUID;

public record Notification(UUID id, UUID orderId, String customerId, String type, String message, Instant createdAt) {
}
