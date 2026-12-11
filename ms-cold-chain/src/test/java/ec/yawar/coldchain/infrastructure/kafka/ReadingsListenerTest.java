package ec.yawar.coldchain.infrastructure.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ec.yawar.coldchain.application.InvalidReadingException;
import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingMetrics;
import ec.yawar.coldchain.application.ReadingProcessing;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.support.Acknowledgment;

class ReadingsListenerTest {

    private final ReadingProcessing processing = mock(ReadingProcessing.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final Acknowledgment ack = mock(Acknowledgment.class);
    private final ReadingsListener listener = new ReadingsListener(processing, new ReadingMetrics(meters));
    private final List<String> stored = new ArrayList<>();

    private ConsumerRecord<String, byte[]> record(String tag) {
        return new ConsumerRecord<>("coldchain.readings", 0, 0, UUID.randomUUID().toString(),
                tag.getBytes(StandardCharsets.UTF_8));
    }

    private List<ConsumerRecord<String, byte[]>> records(String... tags) {
        List<ConsumerRecord<String, byte[]>> records = new ArrayList<>();
        for (String tag : tags) {
            records.add(record(tag));
        }
        return records;
    }

    /** A processor that fails with {@code error} for any batch that contains the record "poison", and stores the rest. */
    private void poisonedBy(RuntimeException error) {
        doAnswer(call -> {
            List<RawReading> batch = call.getArgument(0);
            if (batch.stream().anyMatch(r -> new String(r.payload(), StandardCharsets.UTF_8).equals("poison"))) {
                throw error;
            }
            batch.forEach(r -> stored.add(new String(r.payload(), StandardCharsets.UTF_8)));
            return null;
        }).when(processing).process(any());
    }

    @Test
    void aPoisonRecordInTheMiddleIsIsolatedSkippedAndCountedAndTheOthersAreStored() {
        poisonedBy(new DataIntegrityViolationException("constraint"));

        listener.onReadings(records("a", "b", "c", "poison", "d", "e", "f"), ack);

        assertThat(stored).containsExactlyInAnyOrder("a", "b", "c", "d", "e", "f");
        assertThat(meters.get("coldchain.readings.rejected").tag("stage", "process").tag("reason", "POISON")
                .counter().count()).isEqualTo(1);
        verify(ack).acknowledge();
    }

    @Test
    void severalPoisonRecordsInOneBatchAreAllIsolated() {
        doAnswer(call -> {
            List<RawReading> batch = call.getArgument(0);
            if (batch.stream().anyMatch(r -> new String(r.payload()).startsWith("poison"))) {
                throw new IllegalArgumentException("bad");
            }
            batch.forEach(r -> stored.add(new String(r.payload())));
            return null;
        }).when(processing).process(any());

        listener.onReadings(records("poison1", "a", "poison2", "b", "poison3"), ack);

        assertThat(stored).containsExactlyInAnyOrder("a", "b");
        assertThat(meters.get("coldchain.readings.rejected").tag("reason", "POISON").counter().count()).isEqualTo(3);
    }

    @Test
    void aTransientErrorIsNotSkippedAndNothingIsCommitted() {
        poisonedBy(new QueryTimeoutException("statement timeout"));

        assertThatThrownBy(() -> listener.onReadings(records("a", "poison", "b"), ack))
                .isInstanceOf(QueryTimeoutException.class);

        verify(ack, never()).acknowledge();
        assertThat(meters.find("coldchain.readings.rejected").counters()).isEmpty();
    }

    @Test
    void aWrappedDeterministicCauseIsStillDeterministic() {
        assertThat(ReadingsListener.isDeterministic(new RuntimeException("x",
                new InvalidReadingException("MALFORMED_PAYLOAD", "y")))).isTrue();
        assertThat(ReadingsListener.isDeterministic(new IllegalStateException("database down"))).isFalse();
        assertThat(ReadingsListener.isDeterministic(new QueryTimeoutException("t"))).isFalse();
    }

    @Test
    void aRecordWithoutAFridgeKeyIsLeftOutOfTheBatch() {
        List<ConsumerRecord<String, byte[]>> records = records("a");
        records.add(new ConsumerRecord<>("coldchain.readings", 0, 1, "not-a-fridge", "x".getBytes()));

        listener.onReadings(records, ack);

        verify(processing).process(any());
        assertThat(meters.get("coldchain.readings.rejected").tag("reason", "BAD_KEY").counter().count())
                .isEqualTo(1);
    }
}
