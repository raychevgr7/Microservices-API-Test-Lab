package dev.georgi.portfolio.notification;

import dev.georgi.portfolio.events.OrderStatusChanged;
import java.time.Instant;
import java.util.UUID;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class OrderStatusChangedListener {
    private final NotificationRepository repository;

    OrderStatusChangedListener(NotificationRepository repository) { this.repository = repository; }

    @KafkaListener(topics = "order-status-changed")
    void onOrderStatusChanged(OrderStatusChanged event) {
        String message = "Order %s is %s".formatted(event.orderId(), event.status());
        repository.insert(new Notification(UUID.randomUUID(), event.orderId(), event.customerId(),
                "ORDER_" + event.status(), message, Instant.now()));
    }
}
