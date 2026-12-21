package dev.georgi.portfolio.inventory;

import dev.georgi.portfolio.inventory.v1.InventoryServiceGrpc;
import dev.georgi.portfolio.inventory.v1.ReservationStatus;
import dev.georgi.portfolio.inventory.v1.ReserveInventoryRequest;
import dev.georgi.portfolio.inventory.v1.ReserveInventoryResponse;
import io.grpc.stub.StreamObserver;
import org.springframework.stereotype.Component;

@Component
class InventoryGrpcEndpoint extends InventoryServiceGrpc.InventoryServiceImplBase {
    private final StockRepository stockRepository;

    InventoryGrpcEndpoint(StockRepository stockRepository) {
        this.stockRepository = stockRepository;
    }

    @Override
    public void reserveInventory(ReserveInventoryRequest request,
                                 StreamObserver<ReserveInventoryResponse> observer) {
        if (request.getSku().isBlank() || request.getQuantity() <= 0 || request.getReservationId().isBlank()) {
            observer.onError(io.grpc.Status.INVALID_ARGUMENT
                    .withDescription("sku must be set and quantity must be positive")
                    .asRuntimeException());
            return;
        }

        var remaining = stockRepository.reserve(request.getReservationId(), request.getSku(), request.getQuantity());
        ReserveInventoryResponse response = remaining
                .map(quantity -> ReserveInventoryResponse.newBuilder()
                        .setStatus(ReservationStatus.RESERVED)
                        .setRemainingQuantity(quantity)
                        .build())
                .orElseGet(() -> ReserveInventoryResponse.newBuilder()
                        .setStatus(ReservationStatus.INSUFFICIENT_STOCK)
                        .build());
        observer.onNext(response);
        observer.onCompleted();
    }
}
