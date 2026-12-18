package ec.yawar.distribution;

import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Real PostgreSQL 16 and RabbitMQ 4.2, started once per JVM and shared by every IT of ms-distribution. The whole stack
 * runs: security filter chain, controllers, use cases, JPA and JDBC adapters, outbox relay and consumers. Only the JWT
 * decoder is replaced (tokens are built with {@code jwt()}, as in the other services) and ms-inventory is played by the
 * test. The timers are off: a test runs the dispatcher and the timeout job itself.
 *
 * <p>Time is a test clock set to {@link #NOW} before every test and moved only by the test that needs it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Import(AbstractDistributionIT.TestClockConfig.class)
public abstract class AbstractDistributionIT {

    protected static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    protected static final Duration PATIENCE = Duration.ofSeconds(60);
    protected static final String EVENTS = "yawar.events";
    protected static final String COMMANDS = "yawar.commands";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("distribution_db");

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");

    static {
        POSTGRES.start();
        RABBIT.start();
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

    protected static final ObjectMapper JSON = JsonMapper.builder().build();

    @MockitoBean JwtDecoder jwtDecoder;
    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcClient jdbc;
    @Autowired protected RabbitTemplate rabbit;
    @Autowired protected EnvelopeCodec codec;
    @Autowired TestClock clock;

    @BeforeEach
    void resetStateAndClock() {
        clock.set(NOW);
        jdbc.sql("DELETE FROM distribution_request").update();   // its units and history go with it
        jdbc.sql("DELETE FROM outbox").update();
    }

    protected void moveClockTo(Instant instant) {
        clock.set(instant);
    }

    // --- tokens -------------------------------------------------------------------------------------------------

    protected static JwtRequestPostProcessor role(String role) {
        return jwt().jwt(j -> j.subject(UUID.randomUUID().toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    protected static JwtRequestPostProcessor logistics() {
        return role("logistics");
    }

    // --- outbox -------------------------------------------------------------------------------------------------

    /** The payloads of the outbox rows of a message type, oldest first (published or not). */
    protected List<JsonNode> outbox(String type) {
        return jdbc.sql("SELECT payload::text FROM outbox WHERE event_type = ? ORDER BY created_at, id")
                .param(type).query(String.class).list().stream().map(JSON::readTree).toList();
    }

    // --- messaging ----------------------------------------------------------------------------------------------

    protected static Envelope envelope(String type, String aggregateId, ObjectNode payload) {
        return new Envelope(UUID.randomUUID(), type, aggregateId, 0, Instant.now(), 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-inventory", payload);
    }

    protected void publish(Envelope envelope) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setMessageId(envelope.eventId().toString());
        rabbit.send(EVENTS, envelope.eventType(), new Message(codec.write(envelope), props));
    }

    /** The message has been processed (its inbox row commits together with its effect). */
    protected void awaitInbox(Envelope envelope) {
        await().atMost(PATIENCE).until(() -> inboxRows(envelope.eventId()) > 0);
    }

    protected long inboxRows(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM inbox WHERE event_id = ?").param(eventId).query(Long.class).single();
    }
}
