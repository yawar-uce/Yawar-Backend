package ec.yawar.coldchain.infrastructure.kafka;

import ec.yawar.coldchain.application.InvalidReadingException;
import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingProcessing;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Consumer group {@code coldchain-processor}: one record, one call to the {@link ReadingProcessing} port, then the
 * offset is committed (manual acknowledgement), so a failure replays the record: at-least-once. The records of a
 * fridge share a key and therefore a partition, so they arrive in order at a single consumer.
 */
@Component
class ReadingsListener {

    private final ReadingProcessing processing;

    ReadingsListener(ReadingProcessing processing) {
        this.processing = processing;
    }

    @KafkaListener(id = "coldchain-processor", topics = "${yawar.coldchain.kafka.name}",
            groupId = "${spring.kafka.consumer.group-id:coldchain-processor}",
            autoStartup = "${yawar.coldchain.kafka.consumer-enabled:true}")
    void onReading(ConsumerRecord<String, byte[]> record, Acknowledgment ack) {
        processing.process(new RawReading(fridgeIdOf(record), record.value()));
        ack.acknowledge();
    }

    private static UUID fridgeIdOf(ConsumerRecord<String, byte[]> record) {
        try {
            return UUID.fromString(record.key());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new InvalidReadingException("Record " + record.topic() + "-" + record.partition() + "@"
                    + record.offset() + " has no fridge id as key");
        }
    }
}
