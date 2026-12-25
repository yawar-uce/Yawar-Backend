package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Real gateway on a random port. Stand-ins: WireMock for the Keycloak JWKS endpoint (keys generated here) and for
 * ms-donors (the {@code lb://ms-donors} route is kept and resolved by the simple discovery client).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@ActiveProfiles("it")
public abstract class GatewayITSupport {

    protected static final String ISSUER = "http://keycloak.test/realms/yawar-it";
    protected static final String KID = "test-key";
    protected static final RSAKey KEY = generateKey(KID);
    /** A key that is never published in the JWKS (used to forge tokens). */
    protected static final RSAKey ROGUE_KEY = generateKey(KID);

    protected static final WireMockServer KEYCLOAK = start();
    protected static final WireMockServer DONORS = start();
    protected static final WireMockServer APPOINTMENTS = start();
    protected static final WireMockServer COLD_CHAIN = start();
    protected static final WireMockServer INVENTORY = start();
    protected static final WireMockServer DISTRIBUTION = start();
    protected static final WireMockServer TRACEABILITY = start();
    protected static final WireMockServer NOTIFICATIONS = start();
    protected static final WireMockServer CAMPAIGNS = start();
    protected static final WireMockServer ANALYTICS = start();

    @Autowired
    protected WebTestClient client;

    private static WireMockServer start() {
        // Async responses: a delayed stub must not hold one of the 10 Jetty threads (tests with 100 slow requests).
        WireMockServer server = new WireMockServer(
                WireMockConfiguration.options().dynamicPort().asynchronousResponseEnabled(true));
        server.start();
        return server;
    }

    private static RSAKey generateKey(String kid) {
        try {
            return new RSAKeyGenerator(2048).keyID(kid).generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void gatewayProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> KEYCLOAK.baseUrl() + "/jwks");
        registry.add("spring.cloud.discovery.client.simple.instances.ms-donors[0].uri", DONORS::baseUrl);
        registry.add("spring.cloud.discovery.client.simple.instances.ms-appointments[0].uri", APPOINTMENTS::baseUrl);
        registry.add("spring.cloud.discovery.client.simple.instances.ms-cold-chain[0].uri", COLD_CHAIN::baseUrl);
        registry.add("spring.cloud.discovery.client.simple.instances.ms-inventory[0].uri", INVENTORY::baseUrl);
        registry.add("spring.cloud.discovery.client.simple.instances.ms-distribution[0].uri", DISTRIBUTION::baseUrl);
        registry.add("spring.cloud.discovery.client.simple.instances.ms-traceability[0].uri", TRACEABILITY::baseUrl);
        registry.add("spring.cloud.discovery.client.simple.instances.ms-notifications[0].uri", NOTIFICATIONS::baseUrl);
        registry.add("spring.cloud.discovery.client.simple.instances.ms-campaigns[0].uri", CAMPAIGNS::baseUrl);
        registry.add("spring.cloud.discovery.client.simple.instances.ms-analytics[0].uri", ANALYTICS::baseUrl);
    }

    @BeforeEach
    void resetStubs() {
        publishJwks();
        DONORS.resetAll();
        DONORS.stubFor(get(urlPathEqualTo("/api/v1/donors/me")).willReturn(okJson("{\"donor\":true}")));
        // Any path and method reaches this stub with a 200: the tests of ms-appointments check who gets through.
        APPOINTMENTS.resetAll();
        APPOINTMENTS.stubFor(any(anyUrl()).willReturn(okJson("{\"appointments\":true}")));
        COLD_CHAIN.resetAll();
        COLD_CHAIN.stubFor(any(anyUrl()).willReturn(okJson("{\"fridges\":true}")));
        INVENTORY.resetAll();
        INVENTORY.stubFor(any(anyUrl()).willReturn(okJson("{\"inventory\":true}")));
        DISTRIBUTION.resetAll();
        DISTRIBUTION.stubFor(any(anyUrl()).willReturn(okJson("{\"distribution\":true}")));
        TRACEABILITY.resetAll();
        NOTIFICATIONS.resetAll();
        CAMPAIGNS.resetAll();
        TRACEABILITY.stubFor(any(anyUrl()).willReturn(okJson("{\"traceability\":true}")));
        NOTIFICATIONS.stubFor(any(anyUrl()).willReturn(okJson("{\"notifications\":true}")));
        CAMPAIGNS.stubFor(any(anyUrl()).willReturn(okJson("{\"campaigns\":true}")));
        ANALYTICS.resetAll();
        ANALYTICS.stubFor(any(anyUrl()).willReturn(okJson("{\"analytics\":true}")));
    }

    protected static void publishJwks() {
        KEYCLOAK.resetAll();
        KEYCLOAK.stubFor(get(urlPathEqualTo("/jwks")).willReturn(
                aResponse().withHeader("Content-Type", "application/json")
                        .withBody(new JWKSet(KEY.toPublicJWK()).toString())));
    }

    /** A signed token of a donor with a random subject (so rate limit buckets never collide between tests). */
    protected static String donorToken() {
        return token(KEY, UUID.randomUUID().toString(), ISSUER, List.of("yawar-api"), List.of("donor"), 300);
    }

    protected static String token(RSAKey signingKey, String subject, String issuer, List<String> audience,
                                  List<String> roles, long validForSeconds) {
        try {
            Date now = new Date();
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(subject).issuer(issuer).audience(audience)
                    .issueTime(new Date(now.getTime() - 3_600_000))
                    .expirationTime(new Date(now.getTime() + validForSeconds * 1000))
                    .claim("realm_access", Map.of("roles", roles))
                    .build();
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(signingKey));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    protected static String randomIp() {
        java.util.concurrent.ThreadLocalRandom random = java.util.concurrent.ThreadLocalRandom.current();
        return "198.51.%d.%d".formatted(random.nextInt(1, 255), random.nextInt(1, 255));
    }

    /** GET /api/v1/donors/me, with a bearer token when given. */
    protected WebTestClient.RequestHeadersSpec<?> getMe(String token) {
        // A random client address per call: anonymous requests are limited per IP and all tests share 127.0.0.1.
        WebTestClient.RequestHeadersSpec<?> spec = client.get().uri("/api/v1/donors/me")
                .header("X-Forwarded-For", randomIp());
        if (token != null) {
            spec = spec.header("Authorization", "Bearer " + token);
        }
        return spec;
    }
}
