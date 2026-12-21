package dev.georgi.portfolio.order;

import static org.junit.jupiter.api.Assertions.*;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

class CreateOrderRequestTest {
    @Test
    void validatesDatabaseLengthLimits() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertTrue(validator.validate(new CreateOrderRequest("c", "s".repeat(100), 1)).isEmpty());
            assertFalse(validator.validate(new CreateOrderRequest("c", "s".repeat(101), 1)).isEmpty());
            assertFalse(validator.validate(new CreateOrderRequest("c".repeat(101), "sku", 1)).isEmpty());
        }
    }
}
