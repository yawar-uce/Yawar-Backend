package ec.yawar.coldchain.application;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Counters of the pipeline. Tags are fixed words (a rejection code), never an id or a value of a reading. */
@Component
public class ReadingMetrics {

    private final MeterRegistry meters;
    private final Counter stored;
    private final Counter duplicates;
    private final Counter unknownFridge;

    public ReadingMetrics(MeterRegistry meters) {
        this.meters = meters;
        this.stored = Counter.builder("coldchain.readings.stored").description("Readings written to the time series")
                .register(meters);
        this.duplicates = Counter.builder("coldchain.readings.duplicates")
                .description("Readings already stored (redelivery or replay), absorbed by the natural key")
                .register(meters);
        this.unknownFridge = Counter.builder("coldchain.readings.unknown_fridge")
                .description("Readings of a sensor that is not a registered fridge").register(meters);
    }

    /** {@code stage} is {@code ingest} (MQTT side) or {@code process} (Kafka side). */
    public void rejected(String stage, String code) {
        Counter.builder("coldchain.readings.rejected").description("Readings dropped as invalid")
                .tag("stage", stage).tag("reason", code).register(meters).increment();
    }

    void stored(int count) {
        stored.increment(count);
    }

    void duplicates(int count) {
        duplicates.increment(count);
    }

    void unknownFridge(int count) {
        unknownFridge.increment(count);
    }
}
