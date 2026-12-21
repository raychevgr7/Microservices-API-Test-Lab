package dev.georgi.portfolio.order;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
class OrderController {
    private final OrderApplicationService service;
    private final OrderRepository repository;

    OrderController(OrderApplicationService service, OrderRepository repository) { this.service = service; this.repository = repository; }

    @GetMapping("/{id}")
    ResponseEntity<OrderResponse> get(@PathVariable("id") UUID id, @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.of(repository.findOwned(id, jwt.getSubject()));
    }

    @PostMapping
    ResponseEntity<?> create(@Valid @RequestBody CreateOrderRequest request, @RequestHeader("Idempotency-Key") String idempotencyKey, @AuthenticationPrincipal Jwt jwt) {
        if (!idempotencyKey.matches("[A-Za-z0-9._:-]{1,128}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Idempotency-Key");
        if (!jwt.getSubject().equals(request.customerId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "customerId must match the authenticated user");
        }
        OrderResponse response = service.create(request, idempotencyKey);
        if ("PENDING".equals(response.status())) return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
        if ("REJECTED".equals(response.status())) {
            ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                    "Insufficient stock for sku '%s'".formatted(response.sku()));
            detail.setTitle("Inventory reservation rejected");
            detail.setProperty("orderId", response.id());
            return ResponseEntity.status(HttpStatus.CONFLICT).body(detail);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
