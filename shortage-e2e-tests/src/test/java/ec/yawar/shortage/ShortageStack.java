package ec.yawar.shortage;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.rabbitmq.client.ConnectionFactory;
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
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;

/**
 * The two real services, as they are packaged, with one RabbitMQ, the ClickHouse of ms-analytics (the image, the
 * memory and the settings of the local stack) and the MongoDB of ms-campaigns (a replica set of one node, for its
 * transactions). Keycloak is played by a static JWKS: the services validate signature, issuer, audience and roles
 * exactly as in production. Config server, Eureka and telemetry are switched off. Nothing else of the stack runs:
 * ms-donors and ms-inventory are played by the test on the broker.
 *
 * <p>Before ms-analytics starts, the same jar runs once as the command that writes the fictitious demand.
 */
final class ShortageStack {

    private static final String ISSUER = "http://keycloak.test/realms/yawar-dev";
    private static final String DB_PASSWORD = "shortage-e2e";
    private static final Network NETWORK = Network.newNetwork();
    private static final RSAKey KEY = newKey();

    private static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine")
            .withNetwork(NETWORK).withNetworkAliases("rabbitmq")
            .withCreateContainerCmdModifier(MemoryLimit.mebibytes(512));

    static final GenericContainer<?> CLICKHOUSE = new GenericContainer<>("clickhouse/clickhouse-server:26.8.75.5-alpine")
            .withNetwork(NETWORK).withNetworkAliases("clickhouse")
            .withEnv("CLICKHOUSE_DB", "analytics_db")
            .withEnv("CLICKHOUSE_USER", "analytics_app")
            .withEnv("CLICKHOUSE_PASSWORD", DB_PASSWORD)
            .withCopyFileToContainer(settings("config.d"), "/etc/clickhouse-server/config.d/yawar-small.xml")
            .withCopyFileToContainer(settings("users.d"), "/etc/clickhouse-server/users.d/yawar-small.xml")
            .withExposedPorts(8123)
            .withCreateContainerCmdModifier(MemoryLimit.mebibytes(1024))
            .waitingFor(Wait.forHttp("/ping").forPort(8123).forStatusCode(200));

    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8.0.40").withReplicaSet()
            .withNetwork(NETWORK).withNetworkAliases("mongodb")
            .withCreateContainerCmdModifier(MemoryLimit.mebibytes(512));

    private static final GenericContainer<?> KEYS = new GenericContainer<>("nginx:1.29-alpine")
            .withNetwork(NETWORK).withNetworkAliases("keycloak").withExposedPorts(80)
            .withCreateContainerCmdModifier(MemoryLimit.mebibytes(64))
            .withCopyToContainer(Transferable.of(new JWKSet(KEY.toPublicJWK()).toString()),
                    "/usr/share/nginx/html/certs.json");

    /** The command of the fictitious data: it writes three years of weekly demand and the process ends. */
    private static final GenericContainer<?> DEMO_DATA = analytics()
            .withCommand("java", "-Xmx384m", "-jar", "/app.jar", "--yawar.analytics.demo.generate=true")
            .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(3)));

    /** A shortage of the fictitious data is published only when somebody asks for it: here somebody does. */
    static final GenericContainer<?> ANALYTICS = analytics()
            .withEnv("ANALYTICS_DEMO_PUBLISH_SHORTAGES", "true")
            .withEnv("ANALYTICS_TRAINING_CRON", "-")
            .withExposedPorts(8089)
            .waitingFor(Wait.forHttp("/health/ready").forPort(8089).withStartupTimeout(Duration.ofMinutes(3)));

    /** Told to launch alone whatever it may: the only thing that stops a draft is where it was born. */
    static final GenericContainer<?> CAMPAIGNS = service("shortage.campaigns.jar")
            .dependsOn(RABBIT, MONGO, KEYS)
            .withEnv("CAMPAIGNS_DB_URI", "mongodb://mongodb:27017/campaigns_db?directConnection=true")
            .withEnv("CAMPAIGNS_CONTACT_KEY", "shortage-e2e-contact-key-" + UUID.randomUUID())
            .withEnv("CAMPAIGNS_AUTO_LAUNCH", "true")
            .withExposedPorts(8088)
            .waitingFor(Wait.forHttp("/health/ready").forPort(8088).withStartupTimeout(Duration.ofMinutes(3)));

    static {
        Startables.deepStart(RABBIT, CLICKHOUSE, MONGO, KEYS).join();
        DEMO_DATA.start();
        DEMO_DATA.stop();
        Startables.deepStart(ANALYTICS, CAMPAIGNS).join();
    }

    private ShortageStack() {
    }

    private static GenericContainer<?> analytics() {
        return service("shortage.analytics.jar")
                .dependsOn(RABBIT, CLICKHOUSE, KEYS)
                .withEnv("ANALYTICS_DB_URL", "http://clickhouse:8123")
                .withEnv("ANALYTICS_DB_NAME", "analytics_db")
                .withEnv("ANALYTICS_DB_USER", "analytics_app")
                .withEnv("ANALYTICS_DB_PASSWORD", DB_PASSWORD);
    }

    private static GenericContainer<?> service(String jar) {
        return new GenericContainer<>("eclipse-temurin:21.0.13_9-jre-alpine")
                .withNetwork(NETWORK)
                .withCopyFileToContainer(MountableFile.forHostPath(file(jar)), "/app.jar")
                .withCommand("java", "-Xmx384m", "-jar", "/app.jar")
                .withCreateContainerCmdModifier(MemoryLimit.mebibytes(768))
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
                .withEnv("MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED", "false");
    }

    static String url(GenericContainer<?> service) {
        return "http://" + service.getHost() + ":" + service.getFirstMappedPort();
    }

    /** A connection to the broker of the stack, for the test to listen and to play the services that are not here. */
    static ConnectionFactory broker() {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(RABBIT.getHost());
        factory.setPort(RABBIT.getAmqpPort());
        factory.setUsername(RABBIT.getAdminUsername());
        factory.setPassword(RABBIT.getAdminPassword());
        return factory;
    }

    /** An access token like the ones of Keycloak. */
    static String token(String role) {
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(ISSUER).audience("yawar-api")
                .subject(UUID.randomUUID().toString()).issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plus(Duration.ofHours(1))))
                .claim("realm_access", Map.of("roles", List.of(role))).build();
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(KEY));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("shortage-e2e").algorithm(JWSAlgorithm.RS256).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MountableFile settings(String folder) {
        Path file = Path.of(System.getProperty("shortage.clickhouse.settings"), folder, "yawar-small.xml");
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException(file + " is missing");
        }
        return MountableFile.forHostPath(file);
    }

    private static Path file(String property) {
        Path file = Path.of(System.getProperty(property));
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException(file + " is missing: run ./mvnw -pl shortage-e2e-tests -am verify from the root");
        }
        return file;
    }
}
