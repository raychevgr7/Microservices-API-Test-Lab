package dev.portfolio.notification;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.portfolio.events.OrderStatusChanged;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.flyway.default-schema=notifications", "spring.flyway.schemas=notifications"})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(NotificationKafkaIntegrationTest.TopicConfiguration.class)
class NotificationKafkaIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine").withInitScript("notification-init.sql");
    @Container static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.0")
            .withCreateContainerCmdModifier(cmd -> cmd.withHostName("kafka-test"))
            // Kafka 3.9.0 validates the controller listener as an advertised address.
            .withEnv("KAFKA_LISTENERS", "PLAINTEXT://0.0.0.0:9092,BROKER://0.0.0.0:9093,CONTROLLER://127.0.0.1:9094")
            .withStartupTimeout(Duration.ofSeconds(30));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=notifications");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @TestConfiguration
    static class TopicConfiguration {
        @Bean NewTopic sourceTopic() { return TopicBuilder.name("order-status-changed").partitions(1).replicas(1).build(); }
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder jwtDecoder;

    @Test
    void realKafkaEventIsProjectedOnceAndAvailableViaGraphql() throws Exception {
        UUID orderId = UUID.randomUUID();
        String customer = "kafka-test-" + UUID.randomUUID();
        var event = new OrderStatusChanged(orderId, customer, "SKU", 1, "CONFIRMED", Instant.now());
        String payload = json.writeValueAsString(event);
        long secondOffset;
        try (var producer = producer()) {
            producer.send(new ProducerRecord<>("order-status-changed", orderId.toString(), payload)).get();
            secondOffset = producer.send(new ProducerRecord<>("order-status-changed", orderId.toString(), payload)).get().offset();
        }
        try (var admin = AdminClient.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            await().atMost(Duration.ofSeconds(40)).untilAsserted(() -> {
                var offsets = admin.listConsumerGroupOffsets("notification-service").partitionsToOffsetAndMetadata().get();
                var committed = offsets.get(new TopicPartition("order-status-changed", 0));
                assertNotNull(committed);
                assertTrue(committed.offset() > secondOffset);
            });
        }
        await().atMost(Duration.ofSeconds(40)).untilAsserted(() ->
                assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification WHERE order_id = ?", Integer.class, orderId)));
        var jwt = Jwt.withTokenValue("test-token").header("alg", "test").subject(customer).build();
        when(jwtDecoder.decode("test-token")).thenReturn(jwt);
        String query = json.writeValueAsString(Map.of("query", "query { notifications(customerId: \"" + customer + "\") { orderId type } }"));
        mvc.perform(post("/graphql").header("Authorization", "Bearer test-token").contentType(MediaType.APPLICATION_JSON).content(query))
                .andExpect(status().isOk()).andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data.notifications[0].orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.data.notifications[0].type").value("ORDER_CONFIRMED"));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification WHERE order_id = ?", Integer.class, orderId));
    }

    @Test
    void eventWithOldTypeHeaderIsStillProcessed() throws Exception {
        UUID orderId = UUID.randomUUID();
        var event = new OrderStatusChanged(orderId, "legacy-customer", "SKU", 1, "CONFIRMED", Instant.now());
        var record = new ProducerRecord<>("order-status-changed", orderId.toString(), json.writeValueAsString(event));
        record.headers().add("__TypeId__", "old.package.OrderStatusChanged".getBytes(StandardCharsets.UTF_8));
        try (var producer = producer()) {
            producer.send(record).get();
        }
        await().atMost(Duration.ofSeconds(40)).untilAsserted(() ->
                assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification WHERE order_id = ?", Integer.class, orderId)));
    }

    @Test
    void malformedKafkaRecordIsSentToActualDeadLetterTopic() throws Exception {
        String marker = "invalid-json-" + UUID.randomUUID();
        try (var producer = producer()) {
            producer.send(new ProducerRecord<>("order-status-changed", "bad-key", marker)).get();
        }
        var config = new Properties();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, "dlt-test-" + UUID.randomUUID());
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        try (var consumer = new KafkaConsumer<String, byte[]>(config)) {
            consumer.subscribe(java.util.List.of("order-status-changed.DLT"));
            await().atMost(Duration.ofSeconds(45)).until(() -> {
                for (var record : consumer.poll(Duration.ofMillis(500))) {
                    if (marker.equals(new String(record.value(), StandardCharsets.UTF_8))) return true;
                }
                return false;
            });
        }
    }

    @Test
    void graphqlRequiresAuthenticationAndDoesNotExposeAnotherCustomersNotifications() throws Exception {
        UUID orderId = UUID.randomUUID();
        String customer = "victim-" + UUID.randomUUID();
        var event = new OrderStatusChanged(orderId, customer, "SKU", 1, "CONFIRMED", Instant.now());
        try (var producer = producer()) {
            producer.send(new ProducerRecord<>("order-status-changed", orderId.toString(), json.writeValueAsString(event))).get();
        }
        await().atMost(Duration.ofSeconds(40)).untilAsserted(() ->
                assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification WHERE order_id = ?", Integer.class, orderId)));
        String query = json.writeValueAsString(Map.of("query", "query { notifications(customerId: \"" + customer + "\") { orderId } }"));
        mvc.perform(post("/graphql").contentType(MediaType.APPLICATION_JSON).content(query)).andExpect(status().isUnauthorized());
        var attacker = Jwt.withTokenValue("other-token").header("alg", "test").subject("other-customer").build();
        when(jwtDecoder.decode("other-token")).thenReturn(attacker);
        mvc.perform(post("/graphql").header("Authorization", "Bearer other-token").contentType(MediaType.APPLICATION_JSON).content(query))
                .andExpect(status().isOk()).andExpect(jsonPath("$.errors").isNotEmpty()).andExpect(jsonPath("$.data").doesNotExist());
        String byOrder = json.writeValueAsString(Map.of("query", "query { notificationsByOrder(orderId: \"" + orderId + "\") { orderId } }"));
        mvc.perform(post("/graphql").header("Authorization", "Bearer other-token").contentType(MediaType.APPLICATION_JSON).content(byOrder))
                .andExpect(status().isOk()).andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data.notificationsByOrder").isEmpty());
    }

    private static KafkaProducer<String, String> producer() {
        var config = new Properties();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        return new KafkaProducer<>(config);
    }
}
