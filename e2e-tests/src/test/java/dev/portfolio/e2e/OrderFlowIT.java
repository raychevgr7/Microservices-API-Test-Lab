package dev.portfolio.e2e;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

import io.restassured.http.ContentType;
import io.restassured.RestAssured;
import io.restassured.config.HttpClientConfig;
import io.restassured.response.Response;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class OrderFlowIT {
    private static final String CUSTOMER = "2ce84134-91c3-4f20-b4f3-46f77eab5d58";
    private static final ComposeEnvironment ENV = new ComposeEnvironment();
    private static String gateway;
    private static String token;
    private static String otherToken;

    @BeforeAll static void start() throws Exception {
        RestAssured.config = RestAssured.config().httpClient(HttpClientConfig.httpClientConfig()
                .setParam("http.connection.timeout", 5000).setParam("http.socket.timeout", 10000)
                .setParam("http.connection-manager.timeout", 5000L));
        ENV.start();
        gateway = ENV.url("api-gateway");
        String keycloak = ENV.url("keycloak");
        token = login(keycloak, "e2e-user");

        String adminToken = given().baseUri(keycloak).contentType(ContentType.URLENC)
                .formParam("grant_type", "password").formParam("client_id", "admin-cli")
                .formParam("username", "e2e-admin").formParam("password", ENV.password())
                .post("/realms/master/protocol/openid-connect/token")
                .then().statusCode(200).extract().path("access_token");
        assertNotNull(adminToken);
        String location = given().baseUri(keycloak).auth().oauth2(adminToken).contentType(ContentType.JSON)
                .body(Map.of("username", "e2e-other", "enabled", true, "email", "e2e-other@example.test",
                        "emailVerified", true, "firstName", "E2E", "lastName", "Other", "requiredActions", java.util.List.of(),
                        "credentials", java.util.List.of(Map.of("type", "password", "value", ENV.password(), "temporary", false))))
                .post("/admin/realms/microservices-lab/users").then().statusCode(201).extract().header("Location");
        assertNotNull(location);
        String otherSubject = uuid(location.substring(location.lastIndexOf('/') + 1));
        assertNotEquals(CUSTOMER, otherSubject);
        otherToken = login(keycloak, "e2e-other");
    }

    private static String login(String keycloak, String user) {
        Response response = given().baseUri(keycloak)
                .contentType(ContentType.URLENC)
                .formParam("grant_type", "password").formParam("client_id", "e2e-tests")
                .formParam("username", user).formParam("password", ENV.password())
                .when().post("/realms/microservices-lab/protocol/openid-connect/token");
        assertEquals(200, response.statusCode(), () -> "Keycloak login failed for " + user + ": "
                + response.path("error") + " " + response.path("error_description"));
        String accessToken = response.path("access_token");
        assertNotNull(accessToken);
        return accessToken;
    }

    @AfterAll static void stop() throws Exception { ENV.close(); }

    @Test void confirmedOrderIsReadableAndProducesNotification() throws Exception {
        String sku = stock(3);
        Response response = order(CUSTOMER, sku, 2, key());
        assertEquals(201, response.statusCode());
        String id = uuid(response.path("id"));
        assertOrder(response, id, sku, 2, "CONFIRMED");
        Response get = authenticated().get("/api/orders/{id}", id);
        assertEquals(200, get.statusCode());
        assertOrder(get, id, sku, 2, "CONFIRMED");
        assertEquals("1", ENV.sql("SELECT available_quantity FROM inventory.stock WHERE sku='" + sku + "'"));
        assertNotification(id, "ORDER_CONFIRMED");
    }

    @Test void retryAndConflictingRequestDoNotReserveTwice() throws Exception {
        String sku = stock(3);
        String key = key();
        Response first = order(CUSTOMER, sku, 1, key);
        assertEquals(201, first.statusCode());
        String id = uuid(first.path("id"));
        Response retry = order(CUSTOMER, sku, 1, key);
        assertEquals(201, retry.statusCode());
        assertOrder(retry, id, sku, 1, "CONFIRMED");
        assertEquals(409, order(CUSTOMER, sku, 2, key).statusCode());
        assertEquals("2", ENV.sql("SELECT available_quantity FROM inventory.stock WHERE sku='" + sku + "'"));
        assertEquals("1", ENV.sql("SELECT count(*) FROM inventory.reservation WHERE sku='" + sku + "' AND reserved"));
        assertEquals("1", ENV.sql("SELECT count(*) FROM orders.orders WHERE sku='" + sku + "'"));
    }

    @Test void insufficientStockReturnsProblemAndRejectedNotification() throws Exception {
        String sku = stock(0);
        Response response = order(CUSTOMER, sku, 1, key());
        assertEquals(409, response.statusCode());
        assertEquals("Inventory reservation rejected", response.path("title"));
        assertEquals(409, ((Number) response.path("status")).intValue());
        assertTrue(((String) response.path("detail")).contains(sku));
        String id = uuid(response.path("orderId"));
        Response get = authenticated().get("/api/orders/{id}", id);
        assertEquals(200, get.statusCode());
        assertOrder(get, id, sku, 1, "REJECTED");
        assertEquals("0", ENV.sql("SELECT available_quantity FROM inventory.stock WHERE sku='" + sku + "'"));
        assertNotification(id, "ORDER_REJECTED");
    }

    @Test void rejectsInvalidOrderDataAndIdempotencyKey() {
        assertEquals(400, order(CUSTOMER, "VALIDATION-SKU", 0, key()).statusCode());
        assertEquals(400, order(CUSTOMER, "VALIDATION-SKU", 1, "invalid key").statusCode());
        assertEquals(400, authenticated().contentType(ContentType.JSON)
                .body(Map.of("customerId", CUSTOMER, "sku", "VALIDATION-SKU", "quantity", 1))
                .post("/api/orders").statusCode());
    }

    @Test void gatewayAndServicesEnforceAuthenticationAndOwnership() {
        Map<String, Object> body = Map.of("customerId", CUSTOMER, "sku", "SECURITY-SKU", "quantity", 1);
        assertEquals(401, given().baseUri(gateway).contentType(ContentType.JSON)
                .header("Idempotency-Key", key()).body(body).post("/api/orders").statusCode());
        assertEquals(403, order("another-customer", "SECURITY-SKU", 1, key()).statusCode());
        Map<String, Object> query = Map.of("query", "query { notifications(customerId: \"another-customer\") { orderId } }");
        assertEquals(401, given().baseUri(gateway).contentType(ContentType.JSON).body(query).post("/graphql").statusCode());
        Response forbidden = authenticated().contentType(ContentType.JSON).body(query).post("/graphql");
        assertEquals(200, forbidden.statusCode());
        assertFalse(forbidden.jsonPath().getList("errors").isEmpty());
        assertNull(forbidden.path("data.notifications"));
    }

    @Test void anotherRealUserCannotReadOrderOrItsNotification() throws Exception {
        String sku = stock(1);
        Response created = order(CUSTOMER, sku, 1, key());
        assertEquals(201, created.statusCode());
        String id = uuid(created.path("id"));
        assertNotification(id, "ORDER_CONFIRMED");

        Response orderForOther = given().baseUri(gateway).auth().oauth2(otherToken).get("/api/orders/{id}", id);
        assertEquals(404, orderForOther.statusCode());
        Response createForOther = given().baseUri(gateway).auth().oauth2(otherToken)
                .header("Idempotency-Key", key()).contentType(ContentType.JSON)
                .body(Map.of("customerId", CUSTOMER, "sku", sku, "quantity", 1)).post("/api/orders");
        assertEquals(403, createForOther.statusCode());

        Map<String, Object> query = Map.of("query", "query($id: ID!) { notificationsByOrder(orderId: $id) { orderId customerId type } }",
                "variables", Map.of("id", id));
        Response notificationsForOther = given().baseUri(gateway).auth().oauth2(otherToken)
                .contentType(ContentType.JSON).body(query).post("/graphql");
        assertEquals(200, notificationsForOther.statusCode());
        assertNull(notificationsForOther.path("errors"));
        assertTrue(notificationsForOther.jsonPath().getList("data.notificationsByOrder").isEmpty());

        Map<String, Object> customerQuery = Map.of("query", "query($customer: String!) { notifications(customerId: $customer) { orderId } }",
                "variables", Map.of("customer", CUSTOMER));
        Response customerNotificationsForOther = given().baseUri(gateway).auth().oauth2(otherToken)
                .contentType(ContentType.JSON).body(customerQuery).post("/graphql");
        assertEquals(200, customerNotificationsForOther.statusCode());
        assertFalse(customerNotificationsForOther.jsonPath().getList("errors").isEmpty());
        assertNull(customerNotificationsForOther.path("data.notifications"));
    }

    private static io.restassured.specification.RequestSpecification authenticated() {
        return given().baseUri(gateway).auth().oauth2(token);
    }

    private static Response order(String customer, String sku, int quantity, String key) {
        return authenticated().header("Idempotency-Key", key).contentType(ContentType.JSON)
                .body(Map.of("customerId", customer, "sku", sku, "quantity", quantity)).post("/api/orders");
    }

    private static String stock(int quantity) throws Exception {
        String sku = "E2E-" + UUID.randomUUID().toString().replace("-", "");
        ENV.sql("INSERT INTO inventory.stock (sku, available_quantity) VALUES ('" + sku + "', " + quantity + ")");
        return sku;
    }

    private static String key() { return "e2e-" + UUID.randomUUID(); }

    private static String uuid(String value) {
        assertNotNull(value);
        return UUID.fromString(value).toString();
    }

    private static void assertOrder(Response response, String id, String sku, int quantity, String status) {
        assertEquals(id, response.path("id"));
        assertEquals(CUSTOMER, response.path("customerId"));
        assertEquals(sku, response.path("sku"));
        assertEquals(quantity, ((Number) response.path("quantity")).intValue());
        assertEquals(status, response.path("status"));
        assertNotNull(response.path("createdAt"));
    }

    private static void assertNotification(String orderId, String type) {
        Map<String, Object> query = Map.of("query", "query($id: ID!) { notificationsByOrder(orderId: $id) { orderId customerId type } }",
                "variables", Map.of("id", orderId));
        await().atMost(Duration.ofSeconds(45)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
            Response response = authenticated().contentType(ContentType.JSON).body(query).post("/graphql");
            assertEquals(200, response.statusCode());
            assertNull(response.path("errors"));
            assertEquals(1, response.jsonPath().getList("data.notificationsByOrder").size());
            assertEquals(orderId, response.path("data.notificationsByOrder[0].orderId"));
            assertEquals(CUSTOMER, response.path("data.notificationsByOrder[0].customerId"));
            assertEquals(type, response.path("data.notificationsByOrder[0].type"));
        });
    }
}
