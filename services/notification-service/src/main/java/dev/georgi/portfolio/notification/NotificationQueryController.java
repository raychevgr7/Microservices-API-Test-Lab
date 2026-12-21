package dev.georgi.portfolio.notification;

import java.util.List;
import java.util.UUID;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

@Controller
class NotificationQueryController {
    private final NotificationRepository repository;

    NotificationQueryController(NotificationRepository repository) { this.repository = repository; }

    @QueryMapping
    List<Notification> notifications(@Argument String customerId) {
        return repository.findByCustomerId(customerId);
    }

    @QueryMapping
    List<Notification> notificationsByOrder(@Argument String orderId) {
        return repository.findByOrderId(UUID.fromString(orderId));
    }
}
