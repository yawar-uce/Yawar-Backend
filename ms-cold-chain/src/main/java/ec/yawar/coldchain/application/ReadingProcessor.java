package ec.yawar.coldchain.application;

import ec.yawar.coldchain.domain.Reading;
import ec.yawar.coldchain.domain.ReadingLimits;
import ec.yawar.coldchain.domain.UnknownFridgePolicy;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The processor: one transaction per batch of records of {@code coldchain.readings}. Every reading is inserted with
 * the natural key as arbiter, so the batch can be delivered again (Kafka replay, offset not committed after a
 * failure) with no effect. A record that is not a valid reading is counted and skipped. Any other failure rolls the
 * batch back and propagates: the offsets are not committed and the batch is delivered again. The readings that were
 * new are then handed to the excursion detection, in the same transaction.
 */
@Service
class ReadingProcessor implements ReadingProcessing {

    private static final Logger log = LoggerFactory.getLogger(ReadingProcessor.class);

    private final ReadingCodec codec;
    private final ReadingLimits limits;
    private final ReadingStore store;
    private final UnknownFridgePolicy unknownFridgePolicy;
    private final ReadingMetrics metrics;
    private final ExcursionDetection excursions;
    private final Clock clock;

    ReadingProcessor(ReadingCodec codec, ReadingLimits limits, ReadingStore store,
            UnknownFridgePolicy unknownFridgePolicy, ReadingMetrics metrics, ExcursionDetection excursions,
            Clock clock) {
        this.codec = codec;
        this.limits = limits;
        this.store = store;
        this.unknownFridgePolicy = unknownFridgePolicy;
        this.metrics = metrics;
        this.excursions = excursions;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void process(List<RawReading> batch) {
        List<Reading> readings = new ArrayList<>(batch.size());
        Instant now = clock.instant();
        for (RawReading raw : batch) {
            try {
                Reading reading = codec.decode(raw.fridgeId(), raw.payload());
                // Anything can be written to the topic: the plausibility is checked again (a replay may be old).
                limits.processingRejection(reading, now).ifPresentOrElse(rejection -> {
                    metrics.rejected("process", rejection.name());
                    log.warn("Reading of fridge {} skipped: {}", raw.fridgeId(), rejection);
                }, () -> readings.add(reading));
            } catch (InvalidReadingException e) {
                metrics.rejected("process", e.code());
                log.warn("Record of fridge {} skipped: {}", raw.fridgeId(), e.code());
            }
        }
        if (readings.isEmpty()) {
            return;
        }
        List<Reading> accepted = applyUnknownFridgePolicy(readings);
        List<Reading> inserted = store.insertNew(accepted);
        metrics.stored(inserted.size());
        metrics.duplicates(accepted.size() - inserted.size());
        // Same transaction: the excursion rows and their outbox messages commit or roll back with the readings.
        excursions.afterStored(inserted);
    }

    private List<Reading> applyUnknownFridgePolicy(List<Reading> readings) {
        Set<UUID> ids = new HashSet<>();
        readings.forEach(r -> ids.add(r.fridgeId()));
        Set<UUID> known = store.registeredFridges(ids);
        if (known.containsAll(ids)) {
            return readings;
        }
        List<Reading> kept = new ArrayList<>(readings.size());
        int unknown = 0;
        for (Reading reading : readings) {
            if (known.contains(reading.fridgeId())) {
                kept.add(reading);
            } else {
                unknown++;
                if (unknownFridgePolicy.keeps()) {
                    kept.add(reading);
                }
            }
        }
        metrics.unknownFridge(unknown);
        log.debug("{} readings of unregistered fridges, policy {}", unknown, unknownFridgePolicy);
        return kept;
    }
}
