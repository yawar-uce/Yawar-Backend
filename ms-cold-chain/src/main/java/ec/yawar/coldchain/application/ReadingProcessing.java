package ec.yawar.coldchain.application;

import java.util.List;

/**
 * Inbound port of the processor (consumer group {@code coldchain-processor}): a batch of records came out of the Kafka
 * topic {@code coldchain.readings}. The offsets are committed only when this method returns normally, so processing
 * is at-least-once and must be idempotent (insert with ON CONFLICT DO NOTHING). Records of one fridge are in order.
 */
public interface ReadingProcessing {

    void process(List<RawReading> batch);
}
