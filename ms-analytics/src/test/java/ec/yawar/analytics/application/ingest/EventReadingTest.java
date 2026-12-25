package ec.yawar.analytics.application.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.event.IncomingEvent;
import ec.yawar.analytics.domain.event.StoredEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EventReadingTest {

    private final List<StoredEvent> stored = new ArrayList<>();
    private final FakeSource source = new FakeSource();
    private final EventReading reading = new EventReading(source, new EventIngestion(stored::addAll));

    @Test
    void startingHandsTheIngestionToTheSource() {
        reading.start();

        assertThat(source.sinks).hasSize(1);
        assertThat(reading.isRunning()).isTrue();
        List<IncomingEvent> never = source.sinks.get(0).accept(List.of(new IncomingEvent(UUID.randomUUID(),
                "inventory.unit.expired", "ms-inventory", "u-1", 1, Instant.parse("2090-03-04T15:00:00Z"), 1, "corr-1",
                Map.of("unitId", "u-1", "donorId", "someone"))));
        assertThat(never).isEmpty();
        assertThat(stored).hasSize(1);
        assertThat(stored.get(0).payload()).containsOnlyKeys("unitId");
    }

    @Test
    void startingTwiceReadsOnce() {
        reading.start();
        reading.start();

        assertThat(source.sinks).hasSize(1);
    }

    @Test
    void stoppingStopsTheSourceAndItCanStartAgain() {
        reading.start();
        reading.stop();

        assertThat(source.stops).isEqualTo(1);
        assertThat(reading.isRunning()).isFalse();

        reading.start();

        assertThat(source.sinks).hasSize(2);
        assertThat(reading.isRunning()).isTrue();
    }

    @Test
    void stoppingWhatNeverStartedLeavesTheSourceAlone() {
        reading.stop();

        assertThat(source.stops).isZero();
        assertThat(reading.isRunning()).isFalse();
        reading.start();
        assertThat(reading.isRunning()).as("and it still starts afterwards").isTrue();
    }

    private static final class FakeSource implements EventSource {

        final List<EventSink> sinks = new ArrayList<>();
        int stops;

        @Override
        public void deliverTo(EventSink sink) {
            sinks.add(sink);
        }

        @Override
        public void stop() {
            stops++;
        }
    }
}
