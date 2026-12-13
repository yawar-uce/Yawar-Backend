package ec.yawar.coldchain.application;

import ec.yawar.coldchain.domain.Reading;
import ec.yawar.coldchain.domain.ReadingLimits;
import ec.yawar.coldchain.domain.ReadingRejection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * The ingestor: validates what a sensor sent and hands it to the stream. It returns only after Kafka acknowledged, so
 * the MQTT adapter acknowledges the message after that and not before (a Kafka outage leaves the message with the
 * broker). A reading that can never be valid throws {@link InvalidReadingException}: the adapter drops it.
 */
@Service
class ReadingIngestionService implements ReadingIngestion {

    private final ReadingCodec codec;
    private final ReadingLimits limits;
    private final ReadingStream stream;
    private final Clock clock;
    private final ReadingMetrics metrics;

    ReadingIngestionService(ReadingCodec codec, ReadingLimits limits, ReadingStream stream, Clock clock,
            ReadingMetrics metrics) {
        this.codec = codec;
        this.limits = limits;
        this.stream = stream;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override
    public void ingest(RawReading raw) {
        Reading reading = codec.decode(raw.fridgeId(), raw.payload());
        Instant now = clock.instant();
        // Sampled before the publish: when the callback thread falls behind, the next message is older on arrival.
        metrics.ingestLag(Duration.between(reading.measuredAt(), now));
        Optional<ReadingRejection> rejection = limits.rejection(reading, now);
        if (rejection.isPresent()) {
            throw new InvalidReadingException(rejection.get().name(), "Reading refused: " + rejection.get());
        }
        // Canonical payload: the processor reads one format whatever the sensor's spacing or offset was.
        stream.publish(new RawReading(reading.fridgeId(), codec.encode(reading)));
    }
}
