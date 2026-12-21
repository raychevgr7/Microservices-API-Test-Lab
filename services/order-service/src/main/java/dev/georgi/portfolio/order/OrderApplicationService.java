package dev.georgi.portfolio.order;

import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Service
class OrderApplicationService {
    static final String TOPIC = "order-status-changed";

    private final OrderRepository orderRepository;
    private final OrderRecovery recovery;
    private final TransactionTemplate transactions;

    OrderApplicationService(OrderRepository orderRepository, OrderRecovery recovery, TransactionTemplate transactions) {
        this.orderRepository = orderRepository;
        this.recovery = recovery;
        this.transactions = transactions;
    }

    OrderResponse create(CreateOrderRequest request, String idempotencyKey) {
        UUID id = UUID.randomUUID();
        Instant createdAt = Instant.now();
        Creation creation = transactions.execute(tx -> {
            if (orderRepository.insert(id, request, idempotencyKey, createdAt))
                return new Creation(new OrderResponse(id, request.customerId(), request.sku(), request.quantity(), "PENDING", createdAt), true);
            OrderResponse existing = orderRepository.findByKey(request.customerId(), idempotencyKey);
            if (!existing.sku().equals(request.sku()) || existing.quantity() != request.quantity())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency key already used with a different request");
            return new Creation(existing, false);
        });
        OrderResponse order = creation.order();
        if (!creation.created()) return order;
        try {
            OrderResponse result = transactions.execute(tx -> recovery.process(order.id()));
            if (result != null) return result;
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Order {} remains pending for retry", order.id(), e);
            recovery.defer(order.id());
        }
        return order;
    }

    private record Creation(OrderResponse order, boolean created) {}
}
