package ec.yawar.notifications;

import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.envelope.Exchanges;
import ec.yawar.platform.resilience.ExternalCallExecutor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * Real PostgreSQL 16, RabbitMQ 4.2, Redis and Mailpit, started once per JVM and shared by every IT of ms-notifications. The whole
 * service runs; only the JWT decoder is replaced (tokens are built with {@code jwt()}, as in the other services).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
public abstract class AbstractNotificationsIT {

    protected static final Duration PATIENCE = Duration.ofSeconds(Integer.getInteger("it.patience", 30));

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("notifications_db");

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");

    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.2-alpine").withExposedPorts(6379);

    /** Takes every email of the tests; its API says what arrived. No message leaves this machine. */
    protected static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.34.0")
            .withExposedPorts(1025, 8025);

    protected static final FakeTelegram TELEGRAM = new FakeTelegram();
    protected static final MovableClock CLOCK = new MovableClock();

    static {
        Startables.deepStart(POSTGRES, RABBIT, REDIS, MAILPIT).join();
    }

    @DynamicPropertySource
    static void channels(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        registry.add("yawar.notifications.telegram.api-url", TELEGRAM::url);
    }

    @TestBean(name = "clock", methodName = "movableClock") Clock clock;

    static Clock movableClock() {
        return CLOCK;
    }

    @AfterEach
    void theClockGoesBack() {
        CLOCK.reset();
    }

    @Autowired ExternalCallExecutor externalCalls;

    /**
     * The circuits of Telegram and of the mail count the calls of every test that shares this context: the outage
     * that one test stages must not open them for the next one.
     */
    @AfterEach
    void theCircuitsCloseAgain() {
        externalCalls.circuitBreaker("telegram").reset();
        externalCalls.circuitBreaker("smtp").reset();
    }

    @MockitoBean protected JwtDecoder jwtDecoder;
    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcClient jdbc;
    @Autowired protected RabbitTemplate rabbit;
    @Autowired protected EnvelopeCodec codec;

    /** A signed-in user with those realm roles. */
    protected static JwtRequestPostProcessor as(String... roles) {
        SimpleGrantedAuthority[] authorities = new SimpleGrantedAuthority[roles.length];
        for (int i = 0; i < roles.length; i++) {
            authorities[i] = new SimpleGrantedAuthority("ROLE_" + roles[i]);
        }
        return jwt().jwt(j -> j.subject(UUID.randomUUID().toString())).authorities(authorities);
    }

    protected Envelope envelope(String type, String aggregateId, long version, String payload) {
        return new Envelope(UUID.randomUUID(), type, aggregateId, version, CLOCK.instant(), 1,
                UUID.randomUUID().toString(), null, null, "ms-" + type.substring(0, type.indexOf('.')),
                codec.mapper().readTree(payload));
    }

    protected void send(Envelope envelope) {
        rabbit.send(Exchanges.EVENTS, envelope.eventType(), MessageBuilder.withBody(codec.write(envelope))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON).build());
    }

    protected Envelope publish(String type, String aggregateId, long version, String payload) {
        Envelope envelope = envelope(type, aggregateId, version, payload);
        send(envelope);
        return envelope;
    }

    /** Until the event was handled, also when it changed nothing. */
    protected void waitForTheInbox(UUID eventId) {
        await().atMost(PATIENCE).until(() -> jdbc.sql("SELECT count(*) FROM inbox WHERE event_id = ?").param(eventId)
                .query(Long.class).single() > 0);
    }
}
