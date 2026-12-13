package ec.yawar.coldchain.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Placeholder for both inbound ports until the pipeline exists: it accepts every reading and does nothing with it.
 * YAW-242 replaces the ingestion half (MQTT to Kafka) and YAW-243 the processing half (Kafka to TimescaleDB).
 * Only the fridge id and the size are logged, at debug level: a reading holds no personal data, but there is no
 * reason to print the stream.
 */
@Service
class ReadingIntake implements ReadingIngestion, ReadingProcessing {

    private static final Logger log = LoggerFactory.getLogger(ReadingIntake.class);

    @Override
    public void ingest(RawReading reading) {
        log.debug("reading of fridge {} ingested ({} bytes), no pipeline yet", reading.fridgeId(),
                reading.payload().length);
    }

    @Override
    public void process(RawReading reading) {
        log.debug("reading of fridge {} processed ({} bytes), no pipeline yet", reading.fridgeId(),
                reading.payload().length);
    }
}
