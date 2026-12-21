package dev.georgi.portfolio.order;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

class OrderApplicationServiceTest {
    private final OrderRepository repository = mock(OrderRepository.class);
    private final OrderRecovery recovery = mock(OrderRecovery.class);
    private final TransactionTemplate transactions = mock(TransactionTemplate.class);
    private OrderApplicationService service;

    @BeforeEach
    void setUp() {
        when(transactions.execute(any())).thenAnswer(inv -> ((TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));
        service = new OrderApplicationService(repository, recovery, transactions);
    }

    @Test
    void repeatedKeyReturnsExistingOrderWithoutAnotherReservation() {
        var existing = new OrderResponse(UUID.randomUUID(), "customer", "SKU", 2, "CONFIRMED", Instant.now());
        when(repository.insert(any(), any(), eq("key-1"), any())).thenReturn(false);
        when(repository.findByKey("customer", "key-1")).thenReturn(existing);
        assertEquals(existing, service.create(new CreateOrderRequest("customer", "SKU", 2), "key-1"));
        verifyNoInteractions(recovery);
    }

    @Test
    void repeatedPendingOrderDoesNotBypassScheduledBackoff() {
        var existing = new OrderResponse(UUID.randomUUID(), "customer", "SKU", 2, "PENDING", Instant.now());
        when(repository.insert(any(), any(), eq("key-1"), any())).thenReturn(false);
        when(repository.findByKey("customer", "key-1")).thenReturn(existing);
        assertEquals(existing, service.create(new CreateOrderRequest("customer", "SKU", 2), "key-1"));
        verifyNoInteractions(recovery);
    }

    @Test
    void repeatedKeyWithDifferentPayloadIsRejected() {
        when(repository.insert(any(), any(), eq("key-1"), any())).thenReturn(false);
        when(repository.findByKey("customer", "key-1")).thenReturn(new OrderResponse(UUID.randomUUID(), "customer", "SKU", 2, "CONFIRMED", Instant.now()));
        var error = assertThrows(ResponseStatusException.class, () -> service.create(new CreateOrderRequest("customer", "SKU", 3), "key-1"));
        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verifyNoInteractions(recovery);
    }

    @Test
    void newOrderKeepsItsIdWhenInventoryIsUnavailable() {
        when(repository.insert(any(), any(), eq("key-2"), any())).thenReturn(true);
        when(recovery.process(any())).thenThrow(new IllegalStateException("unavailable"));
        var response = service.create(new CreateOrderRequest("customer", "SKU", 1), "key-2");
        assertEquals("PENDING", response.status());
        verify(recovery).defer(response.id());
    }
}
