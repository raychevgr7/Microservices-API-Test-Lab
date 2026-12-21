package dev.georgi.portfolio.inventory;

import static org.junit.jupiter.api.Assertions.*;
import dev.georgi.portfolio.inventory.v1.InventoryServiceGrpc;
import dev.georgi.portfolio.inventory.v1.ReservationStatus;
import dev.georgi.portfolio.inventory.v1.ReserveInventoryRequest;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class InventoryGrpcIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static JdbcTemplate admin;
    private static DataSource runtimeDataSource;
    private AnnotationConfigApplicationContext context;
    private Server server;
    private ManagedChannel channel;
    private InventoryServiceGrpc.InventoryServiceBlockingStub inventory;

    @Configuration @EnableTransactionManagement static class Transactions { }

    @BeforeAll
    static void migrateDatabase() {
        var adminDataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        admin = new JdbcTemplate(adminDataSource);
        for (String service : new String[]{"orders", "inventory", "notifications"}) {
            admin.execute("CREATE ROLE " + service + "_migrator LOGIN PASSWORD 'integration-migrator'");
            admin.execute("CREATE ROLE " + service + "_app LOGIN PASSWORD 'integration-runtime'");
        }
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        if (!Files.exists(root.resolve("infrastructure/postgres/init/01-create-schemas.sql"))) root = root.resolve("../..").normalize();
        new ResourceDatabasePopulator(new FileSystemResource(root.resolve("infrastructure/postgres/init/01-create-schemas.sql"))).execute(adminDataSource);
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "inventory_migrator", "integration-migrator")
                .schemas("inventory").defaultSchema("inventory").load().migrate();
        String separator = POSTGRES.getJdbcUrl().contains("?") ? "&" : "?";
        runtimeDataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl() + separator + "currentSchema=inventory", "inventory_app", "integration-runtime");
    }

    @BeforeEach
    void startGrpcServer() throws Exception {
        admin.execute("TRUNCATE inventory.reservation");
        admin.update("UPDATE inventory.stock SET available_quantity = 5 WHERE sku = 'DEMO-SKU'");
        context = new AnnotationConfigApplicationContext();
        context.register(Transactions.class);
        context.registerBean(DataSource.class, () -> runtimeDataSource);
        context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(runtimeDataSource));
        context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(runtimeDataSource));
        context.registerBean(StockRepository.class);
        context.refresh();
        server = NettyServerBuilder.forPort(0).addService(new InventoryGrpcEndpoint(context.getBean(StockRepository.class))).build().start();
        channel = ManagedChannelBuilder.forAddress("127.0.0.1", server.getPort()).usePlaintext().build();
        inventory = InventoryServiceGrpc.newBlockingStub(channel);
    }

    @AfterEach
    void stopGrpcServer() throws Exception {
        if (channel != null) channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        if (server != null) server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        if (context != null) context.close();
    }

    @Test
    void reservesOnceAndRejectsInvalidRequest() {
        var request = request("same-reservation", 2);
        assertEquals(ReservationStatus.RESERVED, inventory.reserveInventory(request).getStatus());
        assertEquals(ReservationStatus.RESERVED, inventory.reserveInventory(request).getStatus());
        assertEquals(3, admin.queryForObject("SELECT available_quantity FROM inventory.stock WHERE sku='DEMO-SKU'", Integer.class));
        assertEquals(1, admin.queryForObject("SELECT count(*) FROM inventory.reservation", Integer.class));
        var error = assertThrows(StatusRuntimeException.class, () -> inventory.reserveInventory(request("invalid", 0)));
        assertEquals(Status.Code.INVALID_ARGUMENT, error.getStatus().getCode());
    }

    @Test
    void tenConcurrentReservationsForFiveItemsNeverOversell() throws Exception {
        var start = new CountDownLatch(1);
        var results = new ArrayList<java.util.concurrent.Future<ReservationStatus>>();
        try (var executor = Executors.newFixedThreadPool(10)) {
            for (int i = 0; i < 10; i++) {
                String id = "reservation-" + i;
                results.add(executor.submit(() -> { start.await(); return inventory.withDeadlineAfter(15, TimeUnit.SECONDS).reserveInventory(request(id, 1)).getStatus(); }));
            }
            start.countDown();
            int reserved = 0, rejected = 0;
            for (var result : results) {
                switch (result.get(20, TimeUnit.SECONDS)) {
                    case RESERVED -> reserved++;
                    case INSUFFICIENT_STOCK -> rejected++;
                    default -> fail("Unexpected reservation status");
                }
            }
            assertEquals(5, reserved);
            assertEquals(5, rejected);
        }
        assertEquals(0, admin.queryForObject("SELECT available_quantity FROM inventory.stock WHERE sku='DEMO-SKU'", Integer.class));
        assertEquals(10, admin.queryForObject("SELECT count(*) FROM inventory.reservation", Integer.class));
    }

    @Test
    void simultaneousRetriesOfSameReservationDecreaseStockOnlyOnce() throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { start.await(); return inventory.withDeadlineAfter(15, TimeUnit.SECONDS).reserveInventory(request("shared", 2)); });
            var second = executor.submit(() -> { start.await(); return inventory.withDeadlineAfter(15, TimeUnit.SECONDS).reserveInventory(request("shared", 2)); });
            start.countDown();
            assertEquals(ReservationStatus.RESERVED, first.get(20, TimeUnit.SECONDS).getStatus());
            assertEquals(ReservationStatus.RESERVED, second.get(20, TimeUnit.SECONDS).getStatus());
        }
        assertEquals(3, admin.queryForObject("SELECT available_quantity FROM inventory.stock WHERE sku='DEMO-SKU'", Integer.class));
        assertEquals(1, admin.queryForObject("SELECT count(*) FROM inventory.reservation", Integer.class));
    }

    private static ReserveInventoryRequest request(String id, int quantity) {
        return ReserveInventoryRequest.newBuilder().setReservationId(id).setSku("DEMO-SKU").setQuantity(quantity).build();
    }
}
