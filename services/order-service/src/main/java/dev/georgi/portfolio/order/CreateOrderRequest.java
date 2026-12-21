package dev.georgi.portfolio.order;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateOrderRequest(
        @NotBlank @Size(max = 100) String customerId,
        @NotBlank @Size(max = 100) String sku,
        @Min(1) int quantity) {
}
