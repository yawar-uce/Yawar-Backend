package ec.yawar.coldchain.application;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/** Counters of the pipeline. Tags are fixed words (a rejection code), never an id or a value of a reading. */
@Component
public class ReadingMetrics {

    /** A lag beyond this is a backfill or a replay, not a measure of how far behind the ingestor is. */
    static final Duration MAX_PLAUSIBLE_LAG = Duration.ofHours(1);

    private final MeterRegistry meters;
    /** -1 until the first sample: the gauge is NaN (no data), not 0 (no lag). */
    private final AtomicLong ingestLagMillis = new AtomicLong(-1);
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
        Gauge.builder("coldchain.ingest.lag.seconds", ingestLagMillis, v -> v.get() < 0 ? Double.NaN : v.get() / 1000.0)
                .description("Age of the last reading when the ingestor took it from MQTT (now - measuredAt)")
                .baseUnit("seconds").register(meters);
    }

    /**
     * Samples how old a reading is as the ingestor takes it. A sensor publishes every few seconds, so a value that
     * keeps growing means the ingestor, or the broker queue in front of it, is behind: readings are waiting or were
     * dropped. Future timestamps (clock skew) and values over {@link #MAX_PLAUSIBLE_LAG} are not samples of that.
     */
    void ingestLag(Duration lag) {
        if (lag.isNegative() || lag.compareTo(MAX_PLAUSIBLE_LAG) > 0) {
            return;
        }
        ingestLagMillis.set(lag.toMillis());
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
