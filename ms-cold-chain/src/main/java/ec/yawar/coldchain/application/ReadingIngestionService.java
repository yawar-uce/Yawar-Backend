package ec.yawar.coldchain.application;

import ec.yawar.coldchain.domain.Reading;
import ec.yawar.coldchain.domain.ReadingLimits;
import ec.yawar.coldchain.domain.ReadingRejection;
import java.time.Clock;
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

    ReadingIngestionService(ReadingCodec codec, ReadingLimits limits, ReadingStream stream, Clock clock) {
        this.codec = codec;
        this.limits = limits;
        this.stream = stream;
        this.clock = clock;
    }

    @Override
    public void ingest(RawReading raw) {
        Reading reading = codec.decode(raw.fridgeId(), raw.payload());
        Optional<ReadingRejection> rejection = limits.rejection(reading, clock.instant());
        if (rejection.isPresent()) {
            throw new InvalidReadingException(rejection.get().name(), "Reading refused: " + rejection.get());
        }
        // Canonical payload: the processor reads one format whatever the sensor's spacing or offset was.
        stream.publish(new RawReading(reading.fridgeId(), codec.encode(reading)));
    }
}
