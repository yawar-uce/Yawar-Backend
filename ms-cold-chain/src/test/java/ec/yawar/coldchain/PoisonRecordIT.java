package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;

import ec.yawar.coldchain.domain.Reading;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * What anybody can write to {@code coldchain.readings} (the topic is not only written by the ingestor) must never block
 * the partition: a record that can never be stored is isolated and skipped, a transient failure is retried without
 * committing. Real Kafka, real TimescaleDB; records are written straight to the topic.
 */
class PoisonRecordIT extends AbstractPipelineIT {

    @Autowired KafkaTemplate<String, byte[]> template;

    private void send(UUID fridge, String payload) throws Exception {
        template.send(new ProducerRecord<>("coldchain.readings", fridge.toString(),
                payload.getBytes(StandardCharsets.UTF_8))).get();
    }

    private static boolean contains(Collection<Reading> readings, double temperature) {
        return readings.stream().anyMatch(r -> r.temperature() == temperature);
    }

    @Test
    void recordsThatCanNeverBeProcessedInTheMiddleOfABatchAreSkippedAndTheRestIsStored() throws Exception {
        UUID fridge = UUID.randomUUID();
        Instant t = Instant.now().minusSeconds(120).truncatedTo(ChronoUnit.SECONDS);
        double before = rejected("process", "MALFORMED_PAYLOAD") + rejected("process", "TIMESTAMP_IN_FUTURE");

        send(fridge, payload(t, 4.1));
        send(fridge, "{not json at all");
        send(fridge, payload(t.plusSeconds(1), 4.2));
        send(fridge, payload(Instant.parse("3000-01-01T00:00:00Z"), 4.3));
        send(fridge, "{\"ts\":\"" + t.plusSeconds(2) + "\",\"temperature\":4.4,\"extra\":1}");
        send(fridge, payload(t.plusSeconds(3), 4.5));

        awaitReadings(fridge, 3);
        assertThat(timesOf(fridge)).containsExactly(t, t.plusSeconds(1), t.plusSeconds(3));
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(rejected("process", "MALFORMED_PAYLOAD") + rejected("process", "TIMESTAMP_IN_FUTURE") - before)
                        .isEqualTo(3));
        // The partition was not blocked: the next record behind the poison is processed too.
        send(fridge, payload(t.plusSeconds(4), 4.6));
        awaitReadings(fridge, 4);
    }

    @Test
    void aRecordThatFailsTheDatabaseForEverIsIsolatedByBisectionAndOnlyItIsLost() throws Exception {
        UUID fridge = UUID.randomUUID();
        Instant t = Instant.now().minusSeconds(120).truncatedTo(ChronoUnit.SECONDS);
        double poisonedBefore = rejected("process", "POISON");
        // A reading the database can never take (stands for a constraint violation the validation did not foresee).
        doThrow(new DataIntegrityViolationException("constraint violated")).when(readingStore)
                .insertNew(argThat(batch -> batch != null && contains(batch, 13.37)));

        for (int i = 0; i < 7; i++) {
            send(fridge, payload(t.plusSeconds(i), i == 3 ? 13.37 : 4.0 + i / 10.0));
        }

        awaitReadings(fridge, 6);
        assertThat(timesOf(fridge)).doesNotContain(t.plusSeconds(3)).contains(t, t.plusSeconds(2), t.plusSeconds(4),
                t.plusSeconds(6));
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(rejected("process", "POISON") - poisonedBefore).isEqualTo(1));
        send(fridge, payload(t.plusSeconds(8), 4.9));
        awaitReadings(fridge, 7);
    }

    @Test
    void aTransientFailureIsRetriedWithoutSkippingAnything() throws Exception {
        UUID fridge = UUID.randomUUID();
        Instant t = Instant.now().minusSeconds(120).truncatedTo(ChronoUnit.SECONDS);
        double poisonedBefore = rejected("process", "POISON");
        doThrow(new QueryTimeoutException("statement timeout")).doCallRealMethod().when(readingStore)
                .insertNew(argThat(batch -> batch != null && contains(batch, 4.7)));

        send(fridge, payload(t, 4.1));
        send(fridge, payload(t.plusSeconds(1), 4.7));
        send(fridge, payload(t.plusSeconds(2), 4.2));

        awaitReadings(fridge, 3);
        assertThat(rejected("process", "POISON")).isEqualTo(poisonedBefore);
    }
}
