package ec.yawar.traceability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.traceability.application.ledger.RecordEvent;
import ec.yawar.traceability.domain.ledger.DomainEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

/** The ledger in PostgreSQL: one row per event, no gaps, no forks, and nothing written can be changed. */
class LedgerIT extends AbstractTraceabilityIT {

    @Autowired RecordEvent recordEvent;

    @BeforeEach
    void start() {
        emptyTheLedger();
    }

    @Test
    void anEventIsWrittenOnceEvenWhenTheInboxHasForgottenIt() {
        DomainEvent event = event();

        assertThat(recordEvent.record(event)).isTrue();
        assertThat(recordEvent.record(event)).isFalse();

        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.position()).isEqualTo(1);
            assertThat(row.event().eventId()).isEqualTo(event.eventId());
            assertThat(row.isIntact()).as("the hash still fits what the database returns").isTrue();
        });
    }

    @Test
    void severalWritersAtOnceLeaveNoGapAndNoFork() throws Exception {
        int writers = 6;
        int each = 15;
        CountDownLatch together = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(writers)) {
            List<Future<?>> running = new ArrayList<>();
            for (int w = 0; w < writers; w++) {
                running.add(pool.submit(() -> {
                    together.await();
                    for (int i = 0; i < each; i++) {
                        recordEvent.record(event());
                    }
                    return null;
                }));
            }
            together.countDown();
            for (Future<?> writer : running) {
                writer.get();
            }
        }

        assertThat(rows()).hasSize(writers * each);
        assertTheChainIsWhole();
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE event_ledger SET payload = '{}'", "UPDATE event_ledger SET hash = hash",
            "DELETE FROM event_ledger", "TRUNCATE event_ledger", "TRUNCATE event_ledger CASCADE",
            "DELETE FROM ledger_head", "TRUNCATE ledger_head", "UPDATE ledger_head SET position = 0",
            "UPDATE ledger_head SET hash = repeat('0', 64)"})
    void theOwnerOfTheTableCannotChangeWhatIsWritten(String statement) {
        recordEvent.record(event());
        recordEvent.record(event());

        assertThatThrownBy(() -> jdbc.sql(statement).update()).hasMessageContaining("append-only");

        assertThat(rows()).hasSize(2);
        assertTheChainIsWhole();
    }

    @Test
    void aRowThatDoesNotFollowTheLastOneIsRefusedByTheDatabase() {
        recordEvent.record(event());

        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO event_ledger (position, event_id, event_type, aggregate_id, aggregate_version, occurred_at,
                    recorded_at, producer, correlation_id, payload, previous_hash, hash)
                SELECT 3, gen_random_uuid(), event_type, aggregate_id, aggregate_version, occurred_at, recorded_at,
                    producer, correlation_id, payload, hash, hash FROM event_ledger""").update())
                .hasMessageContaining("append-only");
    }

    private static DomainEvent event() {
        return new DomainEvent(UUID.randomUUID(), "inventory.unit.registered", UUID.randomUUID().toString(), 1,
                Instant.now(), "ms-inventory", UUID.randomUUID().toString(), "{\"n\":1.5,\"ñ\":\"\\u0000\"}");
    }
}
