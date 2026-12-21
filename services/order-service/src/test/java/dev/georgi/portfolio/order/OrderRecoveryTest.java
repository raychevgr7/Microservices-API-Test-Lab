package dev.georgi.portfolio.order;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.georgi.portfolio.events.OrderStatusChanged;
import dev.georgi.portfolio.inventory.v1.InventoryServiceGrpc;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class OrderRecoveryTest {
    @Test
    void malformedOutboxEventIsDeferredAndNextEventIsPublished() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        @SuppressWarnings("unchecked") KafkaTemplate<String, OrderStatusChanged> kafka = mock(KafkaTemplate.class);
        var transactions = mock(TransactionTemplate.class);
        var json = new ObjectMapper().findAndRegisterModules();
        UUID bad = UUID.randomUUID();
        UUID good = UUID.randomUUID();
        var event = new OrderStatusChanged(good, "customer", "SKU", 1, "CONFIRMED", Instant.now());
        ResultSet badRow = mock(ResultSet.class);
        ResultSet goodRow = mock(ResultSet.class);
        when(badRow.getObject(1, UUID.class)).thenReturn(bad);
        when(badRow.getString(2)).thenReturn("invalid-json");
        when(goodRow.getObject(1, UUID.class)).thenReturn(good);
        when(goodRow.getString(2)).thenReturn(json.writeValueAsString(event));
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any()))
                .thenAnswer(inv -> List.of(((RowMapper<?>) inv.getArgument(1)).mapRow(badRow, 0)))
                .thenAnswer(inv -> List.of(((RowMapper<?>) inv.getArgument(1)).mapRow(goodRow, 0)))
                .thenReturn(List.of());
        when(transactions.execute(any())).thenAnswer(inv -> ((TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));
        when(kafka.send(eq(OrderApplicationService.TOPIC), eq(good.toString()), any(OrderStatusChanged.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        var recovery = new OrderRecovery(jdbc, mock(InventoryServiceGrpc.InventoryServiceBlockingStub.class), kafka, transactions, json);

        recovery.publishOutbox();

        verify(jdbc).update(startsWith("UPDATE outbox SET retry_count"), eq(bad));
        verify(jdbc).update(startsWith("UPDATE outbox SET published_at"), eq(good));
        verify(kafka).send(eq(OrderApplicationService.TOPIC), eq(good.toString()), any(OrderStatusChanged.class));
    }
}
