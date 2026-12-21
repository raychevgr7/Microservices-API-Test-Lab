package dev.georgi.portfolio.order;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

class OrderControllerTest {
    @Test
    void rejectsOrderForAnotherCustomerBeforeProcessing() {
        var service = mock(OrderApplicationService.class);
        var controller = new OrderController(service, mock(OrderRepository.class));
        var jwt = Jwt.withTokenValue("token").header("alg", "none").subject("owner").build();
        var error = assertThrows(ResponseStatusException.class, () -> controller.create(new CreateOrderRequest("other", "SKU", 1), "key-1", jwt));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verifyNoInteractions(service);
    }

    @Test
    void rejectsInvalidIdempotencyKey() {
        var controller = new OrderController(mock(OrderApplicationService.class), mock(OrderRepository.class));
        var jwt = Jwt.withTokenValue("token").header("alg", "none").subject("owner").build();
        var error = assertThrows(ResponseStatusException.class, () -> controller.create(new CreateOrderRequest("owner", "SKU", 1), "invalid key", jwt));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }
}
