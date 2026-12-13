package ec.yawar.coldchain.infrastructure.kafka;

import ec.yawar.coldchain.application.InvalidReadingException;
import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingMetrics;
import ec.yawar.coldchain.application.ReadingProcessing;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Consumer group {@code coldchain-processor}: a batch of records, one call to the {@link ReadingProcessing} port, then
 * the offsets are committed (manual acknowledgement). If the port throws (the database is down) nothing is committed
 * and the error handler delivers the same batch again after a back-off: at-least-once, absorbed by the idempotent
 * insert. The records of a fridge share a key and therefore a partition, so they arrive in order at one consumer.
 * A record whose key is not a fridge id can never succeed: it is counted and left out of the batch. A record that
 * fails in the database for a deterministic reason is isolated by splitting the batch (see
 * {@link #processIsolatingPoison}).
 */
@Component
class ReadingsListener {

    private static final Logger log = LoggerFactory.getLogger(ReadingsListener.class);

    private final ReadingProcessing processing;
    private final ReadingMetrics metrics;

    ReadingsListener(ReadingProcessing processing, ReadingMetrics metrics) {
        this.processing = processing;
        this.metrics = metrics;
    }

    @KafkaListener(id = "coldchain-processor", topics = "${yawar.coldchain.kafka.name}",
            groupId = "${spring.kafka.consumer.group-id:coldchain-processor}",
            autoStartup = "${yawar.coldchain.kafka.consumer-enabled:true}",
            batch = "true")
    void onReadings(List<ConsumerRecord<String, byte[]>> records, Acknowledgment ack) {
        List<RawReading> batch = new ArrayList<>(records.size());
        for (ConsumerRecord<String, byte[]> record : records) {
            try {
                batch.add(new RawReading(fridgeIdOf(record), record.value() == null ? new byte[0] : record.value()));
            } catch (InvalidReadingException e) {
                metrics.rejected("process", e.code());
                log.warn("{}", e.getMessage());
            }
        }
        if (!batch.isEmpty()) {
            processIsolatingPoison(batch);
        }
        ack.acknowledge();
    }

    /**
     * One transaction for the batch. If it fails for a reason that will fail again however often it is retried (the
     * data, not the infrastructure), the batch is split in halves, each in its own transaction, until the one record
     * that cannot be processed is alone: it is counted, logged without its payload and skipped, and the others are
     * stored. Anything else (the database is down, a lock timeout) propagates: nothing is committed and the error
     * handler delivers the batch again after a back-off. The halves that were stored are absorbed by the idempotent
     * insert when that happens.
     */
    private void processIsolatingPoison(List<RawReading> batch) {
        try {
            processing.process(batch);
        } catch (RuntimeException e) {
            if (!isDeterministic(e)) {
                throw e;
            }
            if (batch.size() == 1) {
                metrics.rejected("process", "POISON");
                log.warn("Record of fridge {} skipped, it cannot be processed: {}", batch.get(0).fridgeId(),
                        e.getClass().getSimpleName());
                return;
            }
            int middle = batch.size() / 2;
            processIsolatingPoison(batch.subList(0, middle));
            processIsolatingPoison(batch.subList(middle, batch.size()));
        }
    }

    /** Errors caused by the content of a record: they fail the same way on every attempt. */
    static boolean isDeterministic(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof org.springframework.dao.DataIntegrityViolationException
                    || t instanceof IllegalArgumentException || t instanceof InvalidReadingException
                    || t instanceof java.time.DateTimeException || t instanceof ArithmeticException) {
                return true;
            }
        }
        return false;
    }

    private static UUID fridgeIdOf(ConsumerRecord<String, byte[]> record) {
        try {
            return UUID.fromString(record.key());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new InvalidReadingException(InvalidReadingException.BAD_KEY, "Record " + record.topic() + "-"
                    + record.partition() + "@" + record.offset() + " has no fridge id as key");
        }
    }
}
