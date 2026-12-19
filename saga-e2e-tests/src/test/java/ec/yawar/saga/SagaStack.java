package ec.yawar.saga;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;

/**
 * The two real services, as they are packaged, with one PostgreSQL (a database and a role per service, created by the
 * script of the local stack) and one RabbitMQ. Keycloak is played by a static JWKS: the services validate signature,
 * issuer, audience and roles exactly as in production. Config server, Eureka and telemetry are switched off.
 */
final class SagaStack {

    /** Short, so that the test of the timeout ends soon; far longer than a step of the saga takes (under a second). */
    static final Duration SAGA_TIMEOUT = Duration.ofSeconds(15);

    private static final String ISSUER = "http://keycloak.test/realms/yawar-dev";
    private static final String DB_PASSWORD = "saga-e2e";
    private static final Network NETWORK = Network.newNetwork();
    private static final RSAKey KEY = newKey();

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withNetwork(NETWORK).withNetworkAliases("postgres")
            .withEnv(Map.of("DONORS_DB_NAME", "donors_db", "DONORS_DB_USER", "donors_app",
                    "DONORS_DB_PASSWORD", DB_PASSWORD, "KEYCLOAK_DB_NAME", "keycloak_db",
                    "KEYCLOAK_DB_USER", "keycloak_app", "KEYCLOAK_DB_PASSWORD", DB_PASSWORD,
                    "INVENTORY_DB_PASSWORD", DB_PASSWORD, "DISTRIBUTION_DB_PASSWORD", DB_PASSWORD))
            .withCopyFileToContainer(MountableFile.forHostPath(file("saga.databases.script"), 0755),
                    "/docker-entrypoint-initdb.d/01-create-databases.sh");

    private static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine")
            .withNetwork(NETWORK).withNetworkAliases("rabbitmq");

    private static final GenericContainer<?> KEYS = new GenericContainer<>("nginx:1.29-alpine")
            .withNetwork(NETWORK).withNetworkAliases("keycloak").withExposedPorts(80)
            .withCopyToContainer(Transferable.of(new JWKSet(KEY.toPublicJWK()).toString()),
                    "/usr/share/nginx/html/certs.json");

    static final GenericContainer<?> INVENTORY = service("saga.inventory.jar", "INVENTORY", 8084)
            .withEnv("YAWAR_INVENTORY_RESERVATION_SWEEPCRON", "* * * * * *");
    static final GenericContainer<?> DISTRIBUTION = service("saga.distribution.jar", "DISTRIBUTION", 8085)
            .withEnv("DISTRIBUTION_SAGA_TIMEOUT", SAGA_TIMEOUT.toSeconds() + "s")
            .withEnv("DISTRIBUTION_SAGA_SWEEP_CRON", "* * * * * *");

    static {
        Startables.deepStart(INVENTORY, DISTRIBUTION).join();
    }

    private SagaStack() {
    }

    private static GenericContainer<?> service(String jar, String prefix, int port) {
        return new GenericContainer<>("eclipse-temurin:21.0.13_9-jre-alpine")
                .dependsOn(POSTGRES, RABBIT, KEYS)
                .withNetwork(NETWORK)
                .withCopyFileToContainer(MountableFile.forHostPath(file(jar)), "/app.jar")
                .withCommand("java", "-Xmx384m", "-jar", "/app.jar")
                .withEnv(prefix + "_DB_HOST", "postgres")
                .withEnv(prefix + "_DB_SSLMODE", "disable")
                .withEnv(prefix + "_DB_PASSWORD", DB_PASSWORD)
                .withEnv("RABBITMQ_HOST", "rabbitmq")
                .withEnv("RABBITMQ_USER", "guest")
                .withEnv("RABBITMQ_PASSWORD", "guest")
                .withEnv("RABBITMQ_VHOST", "/")
                .withEnv("KEYCLOAK_ISSUER_URI", ISSUER)
                .withEnv("KEYCLOAK_JWK_SET_URI", "http://keycloak/certs.json")
                .withEnv("SPRING_CLOUD_CONFIG_ENABLED", "false")
                .withEnv("SPRING_CLOUD_BUS_ENABLED", "false")
                .withEnv("EUREKA_ENABLED", "false")
                .withEnv("MANAGEMENT_TRACING_EXPORT_ENABLED", "false")
                .withEnv("MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED", "false")
                .withExposedPorts(port)
                .waitingFor(Wait.forHttp("/health/ready").forPort(port).withStartupTimeout(Duration.ofMinutes(3)));
    }

    static String url(GenericContainer<?> service) {
        return "http://" + service.getHost() + ":" + service.getFirstMappedPort();
    }

    /** An access token like the ones of Keycloak; {@code site} is null for the staff. */
    static String token(String role, String site) {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer(ISSUER).audience("yawar-api")
                .subject(UUID.randomUUID().toString()).issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plus(Duration.ofHours(1))))
                .claim("realm_access", Map.of("roles", List.of(role)));
        if (site != null) {
            claims.claim("site", site);
        }
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(),
                    claims.build());
            jwt.sign(new RSASSASigner(KEY));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("saga-e2e").algorithm(JWSAlgorithm.RS256).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path file(String property) {
        Path file = Path.of(System.getProperty(property));
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException(file + " is missing: run ./mvnw -pl saga-e2e-tests -am verify from the root");
        }
        return file;
    }
}
