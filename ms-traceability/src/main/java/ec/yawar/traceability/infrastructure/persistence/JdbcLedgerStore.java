package ec.yawar.traceability.infrastructure.persistence;

import ec.yawar.traceability.application.ledger.LedgerStore;
import ec.yawar.traceability.domain.ledger.DomainEvent;
import ec.yawar.traceability.domain.ledger.LedgerEntry;
import ec.yawar.traceability.domain.ledger.LedgerHead;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** {@link LedgerStore} on PostgreSQL. The triggers of V1 move the head and refuse any other change. */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcLedgerStore implements LedgerStore {

    private final JdbcClient jdbc;

    JdbcLedgerStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public LedgerHead lockHead() {
        return jdbc.sql("SELECT position, hash FROM ledger_head FOR UPDATE")
                .query((rs, n) -> new LedgerHead(rs.getLong("position"), rs.getString("hash"))).single();
    }

    @Override
    public boolean contains(UUID eventId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM event_ledger WHERE event_id = :id)").param("id", eventId)
                .query(Boolean.class).single();
    }

    @Override
    public void append(LedgerEntry entry) {
        DomainEvent event = entry.event();
        jdbc.sql("""
                INSERT INTO event_ledger (position, event_id, event_type, aggregate_id, aggregate_version, occurred_at,
                    recorded_at, producer, correlation_id, payload, previous_hash, hash)
                VALUES (:position, :eventId, :eventType, :aggregateId, :aggregateVersion, :occurredAt, :recordedAt,
                    :producer, :correlationId, :payload, :previousHash, :hash)""")
                .param("position", entry.position())
                .param("eventId", event.eventId())
                .param("eventType", event.eventType())
                .param("aggregateId", event.aggregateId())
                .param("aggregateVersion", event.aggregateVersion())
                .param("occurredAt", event.occurredAt().atOffset(ZoneOffset.UTC))
                .param("recordedAt", entry.recordedAt().atOffset(ZoneOffset.UTC))
                .param("producer", event.producer())
                .param("correlationId", event.correlationId())
                .param("payload", event.payload())
                .param("previousHash", entry.previousHash())
                .param("hash", entry.hash())
                .update();
    }
}
