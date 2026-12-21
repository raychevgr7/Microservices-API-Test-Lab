package dev.georgi.portfolio.order;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.georgi.portfolio.events.OrderStatusChanged;
import dev.georgi.portfolio.inventory.v1.InventoryServiceGrpc;
import dev.georgi.portfolio.inventory.v1.ReservationStatus;
import dev.georgi.portfolio.inventory.v1.ReserveInventoryResponse;
import java.time.Instant;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.FileSystemResource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class OrderPostgresIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static JdbcTemplate jdbc;
    private static JdbcTemplate adminJdbc;
    private static TransactionTemplate transactions;
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private OrderApplicationService service;
    private OrderRecovery recovery;
    private KafkaTemplate<String, OrderStatusChanged> kafka;
    private MockMvc mvc;

    @BeforeAll
    static void migrateDatabase() {
        var admin = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        adminJdbc = new JdbcTemplate(admin);
        for (String service : new String[]{"orders", "inventory", "notifications"}) {
            adminJdbc.execute("CREATE ROLE " + service + "_migrator LOGIN PASSWORD 'integration-migrator'");
            adminJdbc.execute("CREATE ROLE " + service + "_app LOGIN PASSWORD 'integration-runtime'");
        }
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        if (!Files.exists(root.resolve("infrastructure/postgres/init/01-create-schemas.sql"))) root = root.resolve("../..").normalize();
        new ResourceDatabasePopulator(new FileSystemResource(root.resolve("infrastructure/postgres/init/01-create-schemas.sql"))).execute(admin);
        var migrator = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "orders_migrator", "integration-migrator");
        Flyway.configure().dataSource(migrator).schemas("orders").defaultSchema("orders").load().migrate();
        String separator = POSTGRES.getJdbcUrl().contains("?") ? "&" : "?";
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl() + separator + "currentSchema=orders", "orders_app", "integration-runtime");
        jdbc = new JdbcTemplate(dataSource);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        adminJdbc.execute("TRUNCATE TABLE orders.outbox, orders.orders");
        var repository = new OrderRepository(jdbc);
        var inventory = mock(InventoryServiceGrpc.InventoryServiceBlockingStub.class);
        when(inventory.withDeadlineAfter(anyLong(), any())).thenReturn(inventory);
        when(inventory.reserveInventory(any())).thenReturn(ReserveInventoryResponse.newBuilder().setStatus(ReservationStatus.RESERVED).build());
        kafka = mock(KafkaTemplate.class);
        recovery = new OrderRecovery(jdbc, inventory, kafka, transactions, JSON);
        service = new OrderApplicationService(repository, recovery, transactions);
        mvc = MockMvcBuilders.standaloneSetup(new OrderController(service, repository))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();
        var jwt = Jwt.withTokenValue("test-token").header("alg", "none").subject("customer-1").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void sameHttpKeyReturnsSameOrderAndCreatesOneDatabaseRow() throws Exception {
        String body = "{\"customerId\":\"customer-1\",\"sku\":\"SKU-1\",\"quantity\":1}";
        var first = mvc.perform(post("/api/orders").header("Idempotency-Key", "same-key").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        var second = mvc.perform(post("/api/orders").header("Idempotency-Key", "same-key").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        var firstId = JSON.readTree(first).get("id");
        var secondId = JSON.readTree(second).get("id");
        assertNotNull(firstId, "The first response must contain an order ID");
        assertNotNull(secondId, "The retry response must contain an order ID");
        assertTrue(firstId.isTextual());
        assertTrue(secondId.isTextual());
        UUID orderId = UUID.fromString(firstId.textValue());
        assertEquals(orderId, UUID.fromString(secondId.textValue()));
        assertEquals(orderId, jdbc.queryForObject("SELECT id FROM orders WHERE customer_id = 'customer-1' AND idempotency_key = 'same-key'", UUID.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM outbox", Integer.class));
    }

    @Test
    void runtimeRoleCannotModifySchemaOrFlywayHistory() {
        assertFalse(Boolean.TRUE.equals(adminJdbc.queryForObject("SELECT has_schema_privilege('orders_app', 'orders', 'CREATE')", Boolean.class)));
        assertFalse(Boolean.TRUE.equals(adminJdbc.queryForObject("SELECT has_table_privilege('orders_app', 'orders.flyway_schema_history', 'UPDATE')", Boolean.class)));
        assertFalse(Boolean.TRUE.equals(adminJdbc.queryForObject("SELECT has_table_privilege('orders_app', 'orders.flyway_schema_history', 'DELETE')", Boolean.class)));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.execute("CREATE TABLE must_not_be_created(id integer)"));
    }

    @Test
    void concurrentRequestsWithSameKeyDoNotCreateDuplicates() throws Exception {
        var request = new CreateOrderRequest("customer-1", "SKU-1", 1);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { start.await(); return service.create(request, "concurrent-key"); });
            var second = executor.submit(() -> { start.await(); return service.create(request, "concurrent-key"); });
            start.countDown();
            assertEquals(first.get(15, TimeUnit.SECONDS).id(), second.get(15, TimeUnit.SECONDS).id());
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM outbox", Integer.class));
    }

    @Test
    void sameKeyWithDifferentRequestReturnsHttpConflict() throws Exception {
        String first = "{\"customerId\":\"customer-1\",\"sku\":\"SKU-1\",\"quantity\":1}";
        String changed = "{\"customerId\":\"customer-1\",\"sku\":\"SKU-1\",\"quantity\":2}";
        mvc.perform(post("/api/orders").header("Idempotency-Key", "conflict-key").contentType(MediaType.APPLICATION_JSON).content(first)).andExpect(status().isCreated());
        mvc.perform(post("/api/orders").header("Idempotency-Key", "conflict-key").contentType(MediaType.APPLICATION_JSON).content(changed)).andExpect(status().isConflict());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
    }

    @Test
    void badOutboxRecordIsDeferredAndTheNextIsPublished() throws Exception {
        UUID bad = insertOutbox("not-json", 2);
        UUID goodId = UUID.randomUUID();
        var event = new OrderStatusChanged(goodId, "customer-1", "SKU-1", 1, "CONFIRMED", Instant.now());
        insertOutbox(goodId, JSON.writeValueAsString(event), 1);
        when(kafka.send(eq(OrderApplicationService.TOPIC), eq(goodId.toString()), any(OrderStatusChanged.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        recovery.publishOutbox();
        assertEquals(1, jdbc.queryForObject("SELECT retry_count FROM outbox WHERE order_id = ?", Integer.class, bad));
        assertTrue(Boolean.TRUE.equals(jdbc.queryForObject("SELECT published_at IS NOT NULL FROM outbox WHERE order_id = ?", Boolean.class, goodId)));
        assertTrue(Boolean.TRUE.equals(jdbc.queryForObject("SELECT next_retry_at > clock_timestamp() FROM outbox WHERE order_id = ?", Boolean.class, bad)));
    }

    @Test
    void retryDelayStartsAfterSlowKafkaTimeout() throws Exception {
        UUID id = UUID.randomUUID();
        var event = new OrderStatusChanged(id, "customer-1", "SKU-1", 1, "CONFIRMED", Instant.now());
        insertOutbox(id, JSON.writeValueAsString(event), 0);
        AtomicReference<Instant> failureTime = new AtomicReference<>();
        when(kafka.send(eq(OrderApplicationService.TOPIC), eq(id.toString()), any(OrderStatusChanged.class))).thenAnswer(inv -> {
            Thread.sleep(6000);
            failureTime.set(adminJdbc.queryForObject("SELECT clock_timestamp()", java.sql.Timestamp.class).toInstant());
            return CompletableFuture.failedFuture(new TimeoutException("simulated Kafka timeout"));
        });
        recovery.publishOutbox();
        assertEquals(1, jdbc.queryForObject("SELECT retry_count FROM outbox WHERE order_id = ?", Integer.class, id));
        Instant nextRetry = jdbc.queryForObject("SELECT next_retry_at FROM outbox WHERE order_id = ?", java.sql.Timestamp.class, id).toInstant();
        assertTrue(nextRetry.isAfter(failureTime.get().plusSeconds(4)), "Retry must be scheduled after the slow failure");
    }

    private UUID insertOutbox(String payload, int secondsAgo) {
        UUID id = UUID.randomUUID();
        insertOutbox(id, payload, secondsAgo);
        return id;
    }

    private void insertOutbox(UUID id, String payload, int secondsAgo) {
        jdbc.update("INSERT INTO orders(id, customer_id, sku, quantity, status, created_at) VALUES (?, 'customer-1', 'SKU-1', 1, 'CONFIRMED', CURRENT_TIMESTAMP)", id);
        jdbc.update("INSERT INTO outbox(order_id, payload, next_retry_at) VALUES (?, ?, clock_timestamp() - (? * interval '1 second'))", id, payload, secondsAgo);
    }
}
