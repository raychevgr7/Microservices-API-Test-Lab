package dev.georgi.portfolio.gateway;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewaySecurityIntegrationTest {
    private static final String ISSUER = "https://issuer.example.test/realms/lab";
    private static final RSAKey KEY;
    private static final RSAKey OTHER_KEY;
    private static final HttpServer STUB;
    static {
        try {
            KEY = new RSAKeyGenerator(2048).keyID("test-key").generate();
            OTHER_KEY = new RSAKeyGenerator(2048).keyID("test-key").generate();
            STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            STUB.createContext("/jwks", exchange -> {
                byte[] json = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, json.length);
                try (var body = exchange.getResponseBody()) { body.write(json); }
            });
            STUB.createContext("/api/orders", exchange -> {
                byte[] response = "routed-to-orders".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                try (var body = exchange.getResponseBody()) { body.write(response); }
            });
            STUB.start();
        } catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> "http://127.0.0.1:" + STUB.getAddress().getPort() + "/jwks");
        registry.add("spring.cloud.gateway.routes[0].id", () -> "orders");
        registry.add("spring.cloud.gateway.routes[0].uri", () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
        registry.add("spring.cloud.gateway.routes[0].predicates[0]", () -> "Path=/api/orders/**");
    }

    @AfterAll static void stopStub() { STUB.stop(0); }
    @LocalServerPort int port;

    @Test
    void gatewayValidatesRealSignedTokensBeforeRouting() throws Exception {
        var client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        client.get().uri("/api/orders").exchange().expectStatus().isUnauthorized();
        for (String token : new String[]{token(KEY, "other-api", Instant.now().plusSeconds(120)),
                token(KEY, "microservices-api", Instant.now().minusSeconds(120)),
                token(KEY, "microservices-api", Instant.now().plusSeconds(120), "https://wrong-issuer.example.test"),
                token(OTHER_KEY, "microservices-api", Instant.now().plusSeconds(120))}) {
            client.get().uri("/api/orders").headers(headers -> headers.setBearerAuth(token)).exchange().expectStatus().isUnauthorized();
        }
        String valid = token(KEY, "microservices-api", Instant.now().plusSeconds(120));
        client.get().uri("/api/orders").headers(headers -> headers.setBearerAuth(valid)).exchange()
                .expectStatus().isOk().expectBody(String.class).isEqualTo("routed-to-orders");
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    private static String token(RSAKey key, String audience, Instant expires) throws Exception {
        return token(key, audience, expires, ISSUER);
    }

    private static String token(RSAKey key, String audience, Instant expires, String issuer) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(issuer).subject("owner").audience(audience)
                .issueTime(Date.from(Instant.now().minusSeconds(180))).expirationTime(Date.from(expires)).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-key").build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
