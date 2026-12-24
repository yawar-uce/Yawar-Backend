package ec.yawar.traceability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.envelope.Exchanges;
import ec.yawar.traceability.domain.ledger.DomainEvent;
import ec.yawar.traceability.domain.ledger.LedgerEntry;
import ec.yawar.traceability.domain.ledger.LedgerHead;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * Real PostgreSQL 16 and RabbitMQ 4.2, started once per JVM and shared by every IT of ms-traceability. The whole
 * service runs; only the JWT decoder is replaced (tokens are built with {@code jwt()}, as in the other services).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
public abstract class AbstractTraceabilityIT {

    protected static final String EVENTS = Exchanges.EVENTS;
    protected static final String QUEUE = "traceability.events";
    protected static final String DLQ = QUEUE + ".dlq";
    protected static final Duration PATIENCE = Duration.ofSeconds(Integer.getInteger("it.patience", 30));

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("traceability_db");

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");

    static {
        POSTGRES.start();
        RABBIT.start();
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

    /** Only a test can do this: it takes the guards of the ledger away for a moment. */
    protected void emptyTheLedger() {
        withoutGuards("TRUNCATE event_ledger, event_ref, unit_trace, unit_link", "UPDATE ledger_head SET position = 0, hash = repeat('0', 64)");
    }

    protected void withoutGuards(String... statements) {
        StringBuilder script = new StringBuilder("BEGIN; ALTER TABLE event_ledger DISABLE TRIGGER USER; "
                + "ALTER TABLE ledger_head DISABLE TRIGGER USER; ");
        for (String statement : statements) {
            script.append(statement).append("; ");
        }
        script.append("ALTER TABLE event_ledger ENABLE TRIGGER USER; ALTER TABLE ledger_head ENABLE TRIGGER USER; COMMIT");
        jdbc.sql(script.toString()).update();
    }

    /** The whole ledger, read without the code under test. */
    protected List<LedgerEntry> rows() {
        return jdbc.sql("SELECT * FROM event_ledger ORDER BY position").query((rs, n) -> new LedgerEntry(
                rs.getLong("position"), new DomainEvent(rs.getObject("event_id", UUID.class),
                rs.getString("event_type"), rs.getString("aggregate_id"), rs.getLong("aggregate_version"),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(), rs.getString("producer"),
                rs.getString("correlation_id"), rs.getString("payload")),
                rs.getObject("recorded_at", OffsetDateTime.class).toInstant(), rs.getString("previous_hash"),
                rs.getString("hash"))).list();
    }

    protected void assertTheChainIsWhole() {
        LedgerHead head = LedgerHead.GENESIS;
        for (LedgerEntry row : rows()) {
            assertThat(row.position()).isEqualTo(head.position() + 1);
            assertThat(row.previousHash()).isEqualTo(head.hash());
            assertThat(row.isIntact()).isTrue();
            head = row.asHead();
        }
        assertThat(jdbc.sql("SELECT position, hash FROM ledger_head")
                .query((rs, n) -> new LedgerHead(rs.getLong(1), rs.getString(2))).single()).isEqualTo(head);
    }

    protected Envelope envelope(String type, String aggregateId, long version, String payload) {
        return new Envelope(UUID.randomUUID(), type, aggregateId, version, Instant.now(), 1,
                UUID.randomUUID().toString(), null, null, "ms-" + type.substring(0, type.indexOf('.')),
                codec.mapper().readTree(payload));
    }

    protected void send(Envelope envelope) {
        rabbit.send(EVENTS, envelope.eventType(), MessageBuilder.withBody(codec.write(envelope))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON).build());
    }

    protected Envelope publish(String type, String aggregateId, long version, String payload) {
        Envelope envelope = envelope(type, aggregateId, version, payload);
        send(envelope);
        return envelope;
    }
}
