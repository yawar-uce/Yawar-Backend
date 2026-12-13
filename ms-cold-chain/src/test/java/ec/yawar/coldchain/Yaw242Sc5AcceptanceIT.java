package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

/**
 * YAW-242 scenario 5 (YAW-DOC-07 §9.5; derived): given the database fails while a batch is stored, when the
 * transaction fails, then nothing of the batch is visible, the Kafka offset is not committed, and the same batch is
 * delivered again and stored once.
 */
class Yaw242Sc5AcceptanceIT extends AbstractPipelineIT {

    /** Counted on a connection of its own: the transaction of the processor is still open on its connection. */
    private static long committedReadings(UUID fridge) throws Exception {
        try (var connection = java.sql.DriverManager.getConnection(TIMESCALE.getJdbcUrl(), TIMESCALE.getUsername(),
                TIMESCALE.getPassword());
                var statement = connection.prepareStatement("SELECT count(*) FROM reading WHERE sensor_id = ?")) {
            statement.setObject(1, fridge);
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    @Test
    void yaw242_sc5_aDatabaseFailureRollsTheBatchBackAndTheRecordIsRedelivered() throws Exception {
        UUID fridge = UUID.randomUUID();
        Instant at = Instant.now().minusSeconds(20).truncatedTo(ChronoUnit.MILLIS);
        AtomicBoolean visibleWhileFailing = new AtomicBoolean(true);
        // The insert really runs, then the database "fails": the transaction must take the row with it.
        doAnswer(invocation -> {
            Object inserted = invocation.callRealMethod();
            visibleWhileFailing.set(committedReadings(fridge) > 0);
            throw new DataAccessResourceFailureException("simulated database failure");
        }).doCallRealMethod().when(readingStore).insertNew(anyCollection());

        publish(fridge, payload(at, 4.4));

        awaitReadings(fridge, 1);
        assertThat(visibleWhileFailing).isFalse();
        assertThat(timesOf(fridge)).containsExactly(at);
        verify(readingStore, atLeast(2)).insertNew(anyCollection());
    }
}
