package dev.georgi.portfolio.order;

import dev.georgi.portfolio.events.OrderStatusChanged;
import dev.georgi.portfolio.inventory.v1.InventoryServiceGrpc;
import dev.georgi.portfolio.inventory.v1.ReservationStatus;
import dev.georgi.portfolio.inventory.v1.ReserveInventoryRequest;
import java.time.Instant;
import java.util.UUID;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class OrderApplicationService {
    static final String TOPIC = "order-status-changed";

    private final OrderRepository orderRepository;
    private final InventoryServiceGrpc.InventoryServiceBlockingStub inventory;
    private final KafkaTemplate<String, OrderStatusChanged> kafkaTemplate;

    OrderApplicationService(OrderRepository orderRepository,
                            InventoryServiceGrpc.InventoryServiceBlockingStub inventory,
                            KafkaTemplate<String, OrderStatusChanged> kafkaTemplate) {
        this.orderRepository = orderRepository;
        this.inventory = inventory;
        this.kafkaTemplate = kafkaTemplate;
    }

    @Transactional
    OrderResponse create(CreateOrderRequest request) {
        UUID id = UUID.randomUUID();
        Instant createdAt = Instant.now();
        orderRepository.insert(id, request, "PENDING", createdAt);

        var reservation = inventory.reserveInventory(ReserveInventoryRequest.newBuilder()
                .setSku(request.sku())
                .setQuantity(request.quantity())
                .build());
        String status = reservation.getStatus() == ReservationStatus.RESERVED ? "CONFIRMED" : "REJECTED";
        orderRepository.updateStatus(id, status);
        kafkaTemplate.send(TOPIC, id.toString(), new OrderStatusChanged(
                id, request.customerId(), request.sku(), request.quantity(), status, createdAt));
        return new OrderResponse(id, request.customerId(), request.sku(), request.quantity(), status, createdAt);
    }
}
