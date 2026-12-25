package ec.yawar.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import ec.yawar.analytics.application.ingest.EventStore;
import ec.yawar.analytics.infrastructure.clickhouse.ClickHouse;
import ec.yawar.platform.envelope.EnvelopeCodec;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Real ClickHouse 26.8 (the image of the local stack, with an account of its own and 1 GiB, as there) and RabbitMQ
 * 4.2, started once per JVM and shared by every IT of ms-analytics. The whole stack runs: security filter chain,
 * controllers, use cases, the ClickHouse adapter and the consumers. Only the JWT decoder is replaced (tokens are built
 * with {@code jwt()}, as in the other services); the other services are played by the test.
 *
 * <p>Time is a test clock set to {@link #NOW} before every test and moved only by the test that needs it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Import(AbstractAnalyticsIT.TestClockConfig.class)
public abstract class AbstractAnalyticsIT {

    protected static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    protected static final Duration PATIENCE = Duration.ofSeconds(Long.getLong("it.patience", 60));
    protected static final String DATABASE = "analytics_db";
    protected static final String USER = "analytics_app";
    /** Of this run only: the container dies with the JVM. */
    protected static final String PASSWORD = "it-" + UUID.randomUUID();

    /** The image of the local stack and of the chart. */
    @SuppressWarnings("resource")
    static final GenericContainer<?> CLICKHOUSE = new GenericContainer<>("clickhouse/clickhouse-server:26.8.75.5-alpine")
            .withEnv("CLICKHOUSE_DB", DATABASE)
            .withEnv("CLICKHOUSE_USER", USER)
            .withEnv("CLICKHOUSE_PASSWORD", PASSWORD)
            .withCopyFileToContainer(settings("config.d"), "/etc/clickhouse-server/config.d/yawar-small.xml")
            .withCopyFileToContainer(settings("users.d"), "/etc/clickhouse-server/users.d/yawar-small.xml")
            .withExposedPorts(8123)
            .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withMemory(1024L * 1024 * 1024))
            .waitingFor(Wait.forHttp("/ping").forPort(8123).forStatusCode(200));

    @ServiceConnection
    protected static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");

    /** Every connection of the service to ClickHouse goes through this line, which a test can cut. */
    protected static final CutProxy LINE;

    static {
        CLICKHOUSE.start();
        RABBIT.start();
        LINE = new CutProxy(CLICKHOUSE.getHost(), CLICKHOUSE.getMappedPort(8123));
    }

    /** The settings of the local stack, from the repository: the tests run on what a developer runs. */
    private static MountableFile settings(String folder) {
        return MountableFile.forHostPath(Path.of("..", "deploy", "local", "clickhouse", folder, "yawar-small.xml")
                .toAbsolutePath().normalize());
    }

    protected static String clickHouseUrl() {
        return "http://127.0.0.1:" + LINE.port();
    }

    @DynamicPropertySource
    static void clickHouse(DynamicPropertyRegistry registry) {
        registry.add("yawar.analytics.clickhouse.url", AbstractAnalyticsIT::clickHouseUrl);
        registry.add("yawar.analytics.clickhouse.database", () -> DATABASE);
        registry.add("yawar.analytics.clickhouse.user", () -> USER);
        registry.add("yawar.analytics.clickhouse.password", () -> PASSWORD);
    }

    /** A clock the test moves explicitly; everything in the application reads this one. */
    public static final class TestClock extends Clock {
        private volatile Instant instant = NOW;

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClockConfig {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    @MockitoBean JwtDecoder jwtDecoder;
    /** The real store, watched: a test can count its writes or make one of them end badly. */
    @MockitoSpyBean protected EventStore eventStore;
    @Autowired protected MockMvc mvc;
    @Autowired protected ClickHouse clickHouse;
    @Autowired protected RabbitTemplate rabbit;
    @Autowired protected EnvelopeCodec codec;
    @Autowired TestClock clock;

    @AfterEach
    void reconnectClickHouse() {
        LINE.restore();
    }

    /** Tries the assertions until they hold. When the time is over, their last failure is the failure of the test. */
    protected static void eventually(Duration patience, Runnable assertions) {
        long deadline = System.nanoTime() + patience.toNanos();
        while (true) {
            try {
                assertions.run();
                return;
            } catch (AssertionError notYet) {
                if (System.nanoTime() > deadline) {
                    throw notYet;
                }
                LockSupport.parkNanos(Duration.ofMillis(100).toNanos());
            }
        }
    }

    /**
     * Waits until no training is queued or running and nothing waits to be published. A run that ends has already
     * kept what it has to say, and its consumer publishes it at once: after this, no training of the test that
     * calls it writes anything else. For the tests that train through the queue.
     */
    protected void theTrainingsEnd() {
        eventually(PATIENCE, () -> {
            assertThat(clickHouse.query(
                    "SELECT count() AS pending FROM training_runs FINAL WHERE status IN ('QUEUED', 'RUNNING')",
                    Map.of()).getFirst().path("pending").asLong()).as("trainings that have not ended").isZero();
            assertThat(clickHouse.query(
                    "SELECT count() AS pending FROM publications FINAL WHERE published_at IS NULL", Map.of())
                    .getFirst().path("pending").asLong()).as("messages that wait to be published").isZero();
        });
    }

    @BeforeEach
    void resetClock() {
        clock.set(NOW);
    }

    protected void moveClockTo(Instant instant) {
        clock.set(instant);
    }

    /** A token with that realm role. */
    protected static JwtRequestPostProcessor role(String role) {
        return jwt().jwt(j -> j.subject(UUID.randomUUID().toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
