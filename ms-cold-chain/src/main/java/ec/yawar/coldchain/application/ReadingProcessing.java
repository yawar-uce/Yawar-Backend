package ec.yawar.coldchain.application;

/**
 * Inbound port of the processor (consumer group {@code coldchain-processor}): a reading came out of the Kafka topic
 * {@code coldchain.readings}. The offset is committed only when this method returns normally, so processing is
 * at-least-once and must be idempotent (insert with ON CONFLICT DO NOTHING, YAW-243). A
 * {@link InvalidReadingException} marks a record that can never succeed: it is skipped, everything else is retried.
 */
public interface ReadingProcessing {

    void process(RawReading reading);
}
