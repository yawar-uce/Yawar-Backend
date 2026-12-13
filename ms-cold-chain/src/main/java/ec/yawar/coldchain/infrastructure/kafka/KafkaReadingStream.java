package ec.yawar.coldchain.infrastructure.kafka;

import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingStream;
import ec.yawar.coldchain.application.ReadingStreamUnavailableException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Publishes readings to {@code coldchain.readings} with the fridge id as key. The producer is idempotent with
 * acks=all (configuration), and the call waits for the acknowledgement, because the MQTT message may be acknowledged
 * only after Kafka accepted the reading.
 */
@Component
class KafkaReadingStream implements ReadingStream {

    private final KafkaTemplate<String, byte[]> kafka;
    private final String topic;
    private final long acknowledgementTimeoutMs;

    KafkaReadingStream(KafkaTemplate<String, byte[]> kafka, ReadingsTopicProperties properties) {
        this.kafka = kafka;
        this.topic = properties.name();
        // Slightly longer than the producer's own delivery timeout, so the producer's error is the one reported.
        this.acknowledgementTimeoutMs = properties.publishTimeout().toMillis() + 1_000;
    }

    @Override
    public void publish(RawReading reading) {
        try {
            kafka.send(topic, reading.fridgeId().toString(), reading.payload())
                    .get(acknowledgementTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReadingStreamUnavailableException("Interrupted while publishing to " + topic, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new ReadingStreamUnavailableException("Kafka did not acknowledge a reading for " + topic, e);
        }
    }
}
