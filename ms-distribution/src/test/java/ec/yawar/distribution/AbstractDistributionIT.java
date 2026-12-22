package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.distribution.application.RequestService;
import ec.yawar.distribution.domain.BloodType;
import ec.yawar.distribution.domain.Component;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.SagaCommand;
import ec.yawar.distribution.domain.UnitsOrder;
import ec.yawar.distribution.infrastructure.scheduling.PriorityDispatchJob;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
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
import tools.jackson.databind.node.ArrayNode;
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
    protected static final Duration PATIENCE = Duration.ofSeconds(Long.getLong("it.patience", 60));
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

        /** Stands for the queue of ms-inventory: without it a command cannot leave the outbox. Nobody reads it. */
        @Bean
        Declarables commandsOfInventory() {
            Queue queue = QueueBuilder.durable("inventory.commands").maxLength(1000L).build();
            DirectExchange exchange = ExchangeBuilder.directExchange(COMMANDS).durable(true).build();
            Declarables all = new Declarables(queue, exchange);
            for (SagaCommand.Type type : SagaCommand.Type.values()) {
                all.getDeclarables().add(BindingBuilder.bind(queue).to(exchange).with(type.routingKey()));
            }
            return all;
        }
    }

    protected static final ObjectMapper JSON = JsonMapper.builder().build();

    @MockitoBean JwtDecoder jwtDecoder;
    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcClient jdbc;
    @Autowired protected RabbitTemplate rabbit;
    @Autowired protected EnvelopeCodec codec;
    @Autowired protected RequestService requests;
    @Autowired protected PriorityDispatchJob dispatchJob;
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

    /** A token with that realm role and no {@code site}, like the one of an account that does not come from the AD. */
    protected static JwtRequestPostProcessor role(String role) {
        return role(role, null);
    }

    protected static JwtRequestPostProcessor role(String role, String site) {
        return token(role, site, UUID.randomUUID().toString());
    }

    /** A hospital user; {@code site} is the hospital. */
    protected static JwtRequestPostProcessor hospital(String site) {
        return role("hospital", site);
    }

    protected static JwtRequestPostProcessor hospital(String site, String subject) {
        return token("hospital", site, subject);
    }

    private static JwtRequestPostProcessor token(String role, String site, String subject) {
        return jwt().jwt(j -> {
            j.subject(subject);
            if (site != null) {
                j.claim("site", site);
            }
        }).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    protected static JwtRequestPostProcessor logistics() {
        return role("logistics");
    }

    // --- data ---------------------------------------------------------------------------------------------------

    /** A new request of two O_NEG red cell units. */
    protected UUID create(String hospital, Priority priority) {
        return requests.create(new UnitsOrder(BloodType.O_NEG, Component.RBC, 2, priority),
                new HospitalCode(hospital), UUID.randomUUID().toString()).id();
    }

    /** The dispatcher runs and the request, which must get its turn, asks for its units. */
    protected UUID askReservation(UUID request) {
        dispatchJob.run();
        UUID reservation = (UUID) row(request).get("reservation_id");
        assertThat(row(request)).containsEntry("pending_step", "RESERVE");
        return reservation;
    }

    protected Map<String, Object> row(UUID request) {
        return jdbc.sql("SELECT status, status_reason, pending_step, attempts, reservation_id, version "
                + "FROM distribution_request WHERE id = ?").param(request).query().singleRow();
    }

    protected String statusOf(UUID request) {
        return (String) row(request).get("status");
    }

    protected long version(UUID request) {
        return (Long) row(request).get("version");
    }

    /** The history as {@code from>to:reason}, oldest first. */
    protected List<String> history(UUID request) {
        return jdbc.sql("SELECT coalesce(from_status, 'null') || '>' || to_status || ':' || coalesce(reason, 'null') "
                + "FROM request_status_history WHERE request_id = ? ORDER BY id").param(request)
                .query(String.class).list();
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

    protected static Envelope unitsReserved(UUID request, UUID reservation, int quantity) {
        ObjectNode payload = reservationPayload(request, reservation).put("bloodType", "O_NEG")
                .put("component", "RBC").put("quantity", quantity)
                .put("expiresAt", NOW.plus(Duration.ofMinutes(30)).toString());
        ArrayNode units = payload.putArray("units");
        for (int i = 0; i < quantity; i++) {
            units.addObject().put("unitId", UUID.randomUUID().toString()).put("bankId", UUID.randomUUID().toString())
                    .put("expiresAt", NOW.plus(Duration.ofDays(5L + i)).toString()).putNull("fridgeId");
        }
        return envelope("inventory.units.reserved", reservation.toString(), payload);
    }

    protected static Envelope reservationRejected(UUID request, UUID reservation) {
        return envelope("inventory.reservation.rejected", reservation.toString(),
                reservationPayload(request, reservation).put("bloodType", "O_NEG").put("component", "RBC")
                        .put("quantity", 2).put("reason", "INSUFFICIENT_STOCK"));
    }

    /** {@code inventory.dispatch.confirmed} or {@code inventory.units.delivered}. */
    protected static Envelope unitsEvent(String type, UUID request, UUID reservation) {
        ObjectNode payload = reservationPayload(request, reservation);
        payload.putArray("unitIds").add(UUID.randomUUID().toString());
        return envelope(type, reservation.toString(), payload);
    }

    protected static Envelope reservationReleased(UUID request, UUID reservation, String reason) {
        ObjectNode payload = JSON.createObjectNode().put("reservationId", reservation.toString())
                .put("requestId", request.toString()).put("reason", reason);
        payload.putArray("unitIds").add(UUID.randomUUID().toString());
        return envelope("inventory.reservation.released", reservation.toString(), payload);
    }

    private static ObjectNode reservationPayload(UUID request, UUID reservation) {
        return JSON.createObjectNode().put("reservationId", reservation.toString())
                .put("requestId", request.toString());
    }

    /** Publishes an event of ms-inventory and waits until it was consumed. */
    protected void deliver(Envelope event) {
        publish(event);
        awaitInbox(event);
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

    // --- assertions ---------------------------------------------------------------------------------------------

    /** An RFC 7807 answer of this service: status, media type {@code application/problem+json} and problem type. */
    protected static ResultActions expectProblem(ResultActions result, int status, String type) throws Exception {
        return result.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/" + type))
                .andExpect(jsonPath("$.status").value(status));
    }

    // --- concurrency ------------------------------------------------------------------------------------------

    /** Runs everything at the same instant, one thread each, and returns the results in the order given. */
    @SafeVarargs
    protected static <T> List<T> atOnce(Callable<T>... instances) throws Exception {
        CyclicBarrier start = new CyclicBarrier(instances.length);
        try (ExecutorService pool = Executors.newFixedThreadPool(instances.length)) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> instance : instances) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return instance.call();
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(PATIENCE.toSeconds(), TimeUnit.SECONDS));
            }
            return results;
        }
    }
}
