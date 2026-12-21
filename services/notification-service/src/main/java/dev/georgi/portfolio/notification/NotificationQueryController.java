package dev.georgi.portfolio.notification;

import java.util.List;
import java.util.UUID;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.access.AccessDeniedException;

@Controller
class NotificationQueryController {
    private final NotificationRepository repository;

    NotificationQueryController(NotificationRepository repository) { this.repository = repository; }

    @QueryMapping
    List<Notification> notifications(@Argument("customerId") String customerId, @AuthenticationPrincipal Jwt jwt) {
        if (!jwt.getSubject().equals(customerId)) throw new AccessDeniedException("Access denied");
        return repository.findByCustomerId(customerId);
    }

    @QueryMapping
    List<Notification> notificationsByOrder(@Argument("orderId") String orderId, @AuthenticationPrincipal Jwt jwt) {
        return repository.findByOrderIdAndCustomerId(UUID.fromString(orderId), jwt.getSubject());
    }
}
