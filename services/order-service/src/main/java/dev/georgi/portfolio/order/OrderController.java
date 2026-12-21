package dev.georgi.portfolio.order;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
class OrderController {
    private final OrderApplicationService service;

    OrderController(OrderApplicationService service) { this.service = service; }

    @PostMapping
    ResponseEntity<?> create(@Valid @RequestBody CreateOrderRequest request) {
        OrderResponse response = service.create(request);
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
