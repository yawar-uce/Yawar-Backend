package ec.yawar.coldchain.application;

import ec.yawar.coldchain.domain.Reading;
import java.util.UUID;

/**
 * Outbound port that turns the payload of a sensor message into a {@link Reading} and back. The same canonical
 * payload travels in Kafka, so the processor reads what the ingestor wrote.
 */
public interface ReadingCodec {

    /**
     * Strict parsing: exactly the documented fields with the documented types, nothing else.
     *
     * @throws InvalidReadingException with code {@link InvalidReadingException#MALFORMED}; its message never
     *                                 contains the payload
     */
    Reading decode(UUID fridgeId, byte[] payload);

    /** The canonical payload, {@code {"ts":"<ISO-8601 instant>","temperature":<number>}}. */
    byte[] encode(Reading reading);
}
