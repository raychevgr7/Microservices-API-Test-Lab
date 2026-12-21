package dev.georgi.portfolio.order;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(OrderController.class)
@Import(SecurityConfiguration.class)
class OrderSecurityIntegrationTest {
    private static final String ISSUER = "https://issuer.example.test/realms/lab";
    private static final RSAKey KEY;
    private static final RSAKey OTHER_KEY;
    private static final HttpServer JWKS;
    static {
        try {
            KEY = new RSAKeyGenerator(2048).keyID("test-key").generate();
            OTHER_KEY = new RSAKeyGenerator(2048).keyID("test-key").generate();
            JWKS = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            JWKS.createContext("/jwks", exchange -> {
                byte[] json = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, json.length);
                try (var body = exchange.getResponseBody()) { body.write(json); }
            });
            JWKS.start();
        } catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/jwks");
    }

    @AfterAll static void stopJwks() { JWKS.stop(0); }
    @Autowired MockMvc mvc;
    @MockitoBean OrderApplicationService service;
    @MockitoBean OrderRepository repository;

    @BeforeEach
    void setUp() {
        when(service.create(any(), anyString())).thenReturn(new OrderResponse(UUID.randomUUID(), "owner", "SKU", 1, "CONFIRMED", Instant.now()));
    }

    @Test
    void requiresTokenAndRejectsBadSignatureExpiredTokenAndWrongAudience() throws Exception {
        String body = "{\"customerId\":\"owner\",\"sku\":\"SKU\",\"quantity\":1}";
        mvc.perform(post("/api/orders").header("Idempotency-Key", "key").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        for (String token : new String[]{token(KEY, "other-api", Instant.now().plusSeconds(120)),
                token(KEY, "microservices-api", Instant.now().minusSeconds(120)),
                token(KEY, "microservices-api", Instant.now().plusSeconds(120), "https://wrong-issuer.example.test"),
                token(OTHER_KEY, "microservices-api", Instant.now().plusSeconds(120))}) {
            mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token).header("Idempotency-Key", "key")
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(service);
    }

    @Test
    void acceptsValidTokenAndRejectsAnotherCustomer() throws Exception {
        String token = token(KEY, "microservices-api", Instant.now().plusSeconds(120));
        mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token).header("Idempotency-Key", "key")
                .contentType(MediaType.APPLICATION_JSON).content("{\"customerId\":\"owner\",\"sku\":\"SKU\",\"quantity\":1}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token).header("Idempotency-Key", "key")
                .contentType(MediaType.APPLICATION_JSON).content("{\"customerId\":\"someone-else\",\"sku\":\"SKU\",\"quantity\":1}"))
                .andExpect(status().isForbidden());
        verify(service, times(1)).create(any(), anyString());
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
