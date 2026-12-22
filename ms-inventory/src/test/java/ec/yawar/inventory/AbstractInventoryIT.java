package ec.yawar.inventory;

import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Real PostgreSQL 16 and RabbitMQ 4.2, started once per JVM and shared by every IT of ms-inventory. The whole stack
 * runs: security filter chain, controllers, use cases, JPA and JDBC adapters, outbox relay and consumers. Only the JWT
 * decoder is replaced (tokens are built with {@code jwt()}, as in the other services).
 *
 * <p>Time is a test clock set to {@link #NOW} before every test and moved only by the test that needs it, so no result
 * depends on the wall clock. Every IT uses this one configuration, so they share one Spring context and one set of
 * queues.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Import(AbstractInventoryIT.TestClockConfig.class)
public abstract class AbstractInventoryIT {

    protected static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    protected static final Duration PATIENCE = Duration.ofSeconds(60);
    protected static final String EVENTS = "yawar.events";
    protected static final String COMMANDS = "yawar.commands";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("inventory_db");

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
        jdbc.sql("DELETE FROM unit_status_history").update();
        jdbc.sql("DELETE FROM blood_unit").update();
        jdbc.sql("DELETE FROM reservation").update();
        jdbc.sql("DELETE FROM stock_alert").update();
        jdbc.sql("DELETE FROM stock_threshold").update();
        jdbc.sql("UPDATE threshold_config SET default_minimum = 0, version = 0 WHERE id = 1").update();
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

    protected static JwtRequestPostProcessor administrator() {
        return role("administrator");
    }

    protected static JwtRequestPostProcessor auditor() {
        return role("auditor");
    }

    protected static JwtRequestPostProcessor hospital() {
        return role("hospital");
    }

    // --- data ---------------------------------------------------------------------------------------------------

    /** The default minimum of every stock; the base state is 0 (nothing is ever critical). */
    protected void defaultMinimum(int minimum) {
        jdbc.sql("UPDATE threshold_config SET default_minimum = ? WHERE id = 1").param(minimum).update();
    }

    /** A unit written straight to the table; {@code bloodType} null only for QUARANTINE and DISCARDED. */
    protected UUID unit(UnitStatus status, BloodType bloodType, Component component, UUID bankId, Instant expiresAt,
            UUID fridgeId) {
        UUID id = UUID.randomUUID();
        UUID reservation = null;
        if (status == UnitStatus.RESERVED || status == UnitStatus.IN_TRANSIT || status == UnitStatus.DELIVERED) {
            reservation = reservation(status == UnitStatus.RESERVED ? "CONFIRMED"
                    : status == UnitStatus.IN_TRANSIT ? "DISPATCHED" : "DELIVERED", bloodType, component, 1,
                    NOW.plus(Duration.ofMinutes(30)));
        }
        jdbc.sql("INSERT INTO blood_unit (id, donation_id, donor_id, blood_type, component, collected_at, "
                        + "expires_at, status, bank_id, fridge_id, reservation_id, discard_reason) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, UUID.randomUUID(), UUID.randomUUID(), bloodType == null ? null : bloodType.name(),
                        component.name(), expiresAt.minus(Duration.ofDays(400)).atOffset(ZoneOffset.UTC),
                        expiresAt.atOffset(ZoneOffset.UTC), status.name(), bankId, fridgeId, reservation,
                        status == UnitStatus.DISCARDED ? "DAMAGED" : null)
                .update();
        return id;
    }

    /** An AVAILABLE unit that expires the given number of days after {@link #NOW}. */
    protected UUID available(BloodType bloodType, Component component, UUID bankId, int expiresInDays) {
        return unit(UnitStatus.AVAILABLE, bloodType, component, bankId, NOW.plus(Duration.ofDays(expiresInDays)),
                null);
    }

    protected UUID reservation(String status, BloodType bloodType, Component component, int quantity,
            Instant expiresAt) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO reservation (id, request_id, blood_type, component, quantity, status, expires_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(id, UUID.randomUUID(), bloodType == null ? null : bloodType.name(), component.name(),
                        quantity, status, "CONFIRMED".equals(status) ? expiresAt.atOffset(ZoneOffset.UTC) : null)
                .update();
        return id;
    }

    protected Map<String, Object> unitRow(UUID id) {
        return jdbc.sql("SELECT status, blood_type, reservation_id, fridge_id, discard_reason, discard_note, version "
                + "FROM blood_unit WHERE id = ?").param(id).query().singleRow();
    }

    protected String unitStatus(UUID id) {
        return (String) unitRow(id).get("status");
    }

    protected String reservationStatus(UUID id) {
        return jdbc.sql("SELECT status FROM reservation WHERE id = ?").param(id).query(String.class).optional()
                .orElse(null);
    }

    protected List<UUID> unitsOf(UUID reservationId) {
        return jdbc.sql("SELECT id FROM blood_unit WHERE reservation_id = ? ORDER BY expires_at, id")
                .param(reservationId).query(UUID.class).list();
    }

    // --- outbox -------------------------------------------------------------------------------------------------

    /** The payloads of the outbox rows of an event type, oldest first (published or not). */
    protected List<JsonNode> outbox(String eventType) {
        return jdbc.sql("SELECT payload::text FROM outbox WHERE event_type = ? ORDER BY created_at, id")
                .param(eventType).query(String.class).list().stream().map(JSON::readTree).toList();
    }

    protected long outboxCount(String eventType) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE event_type = ?").param(eventType).query(Long.class)
                .single();
    }

    // --- messaging ----------------------------------------------------------------------------------------------

    protected static Envelope envelope(String type, String aggregateId, long version, String producer,
            ObjectNode payload) {
        return new Envelope(UUID.randomUUID(), type, aggregateId, version, Instant.now(), 1,
                "corr-" + UUID.randomUUID(), null, null, producer, payload);
    }

    protected void publish(String exchange, Envelope envelope) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setMessageId(envelope.eventId().toString());
        rabbit.send(exchange, envelope.eventType(), new Message(codec.write(envelope), props));
    }

    /** Every given message has been processed (its inbox row commits together with its effect). */
    protected void awaitInbox(Envelope... envelopes) {
        await().atMost(PATIENCE).until(() -> {
            for (Envelope envelope : envelopes) {
                if (inboxRows(envelope.eventId()) == 0) {
                    return false;
                }
            }
            return true;
        });
    }

    protected long inboxRows(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM inbox WHERE event_id = ?").param(eventId).query(Long.class).single();
    }

    // --- assertions ---------------------------------------------------------------------------------------------

    protected static String json(Object value) {
        return JSON.writeValueAsString(value);
    }

    /** An RFC 7807 answer of this service: status, media type {@code application/problem+json} and problem type. */
    protected static ResultActions expectProblem(ResultActions result, int status, String type) throws Exception {
        return result.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/" + type))
                .andExpect(jsonPath("$.status").value(status));
    }
}
