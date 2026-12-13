package ec.yawar.coldchain.infrastructure.mqtt;

import ec.yawar.coldchain.application.InvalidReadingException;
import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingIngestion;
import ec.yawar.coldchain.application.ReadingMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.integration.StaticMessageHeaderAccessor;
import org.springframework.integration.acks.SimpleAcknowledgment;
import org.springframework.integration.mqtt.support.MqttHeaderAccessor;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandler;

/**
 * Hands every MQTT message of {@code yawar/coldchain/{fridgeId}/temp} to the {@link ReadingIngestion} port and then,
 * only then, acknowledges it to the broker (YAW-DOC-07 §9.5, "Kafka does not respond: stop acknowledging MQTT").
 *
 * <p><b>Back-pressure when the port fails (Kafka down).</b> The handler keeps the message and retries the port with a
 * capped, jittered back-off until it succeeds, and acknowledges only then. It blocks the Paho callback thread on
 * purpose: that is the back-pressure. An MQTT 5 broker does not redeliver a message on the same connection, so merely
 * returning without an acknowledgement would use up one slot of the {@code receive-maximum} window per failure
 * and, after {@code receive-maximum} failures, the broker would stop sending for good, even after Kafka came back. While
 * the thread waits, at most {@code receive-maximum} messages are in flight (one here, the others in Paho's callback
 * queue) and the broker queues the rest in the persistent session (bounded by Mosquitto: see mosquitto.conf).
 * The wait is interruptible and ends at shutdown, leaving the message unacknowledged for the broker to redeliver; a
 * lost connection has the same outcome, and the duplicate is absorbed by the idempotent insert.
 *
 * <p>A message that can never be ingested (a topic without a fridge id, a malformed or implausible payload) is
 * acknowledged and dropped with a counter and a warning that names the fridge and the kind of fault, never the
 * payload: leaving it unacknowledged would make the broker redeliver it for ever.
 */
class MqttReadingHandler implements MessageHandler, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(MqttReadingHandler.class);

    private final ReadingIngestion ingestion;
    private final ReadingMetrics metrics;
    private final long retryInitialMs;
    private final long retryMaxMs;
    private final Counter retries;
    /** Epoch millis since which the current message is being retried; 0 when nothing is stalled. */
    private final AtomicLong stalledSince = new AtomicLong();
    private volatile boolean running = true;
    private volatile Thread worker;

    MqttReadingHandler(ReadingIngestion ingestion, ReadingMetrics metrics, MeterRegistry meters, Duration retryInitial,
            Duration retryMax) {
        this.ingestion = ingestion;
        this.metrics = metrics;
        this.retryInitialMs = Math.max(1, retryInitial.toMillis());
        this.retryMaxMs = Math.max(retryInitialMs, retryMax.toMillis());
        this.retries = Counter.builder("coldchain.ingest.publish.retries")
                .description("Times the publish of a reading to the stream failed and was retried").register(meters);
        Gauge.builder("coldchain.ingest.publish.stalled.seconds", this, MqttReadingHandler::stalledSeconds)
                .description("Seconds the ingestor has been retrying one reading (Kafka down); 0 when it is flowing")
                .register(meters);
    }

    /** True while a reading is waiting for the stream (the MQTT message is held unacknowledged). */
    boolean retrying() {
        return stalledSince.get() != 0;
    }

    long stalledSeconds() {
        long since = stalledSince.get();
        return since == 0 ? 0 : Math.max(0, (System.currentTimeMillis() - since) / 1000);
    }

    @Override
    public void handleMessage(Message<?> message) {
        SimpleAcknowledgment ack = StaticMessageHeaderAccessor.getAcknowledgment(message);
        String topic = MqttHeaderAccessor.receivedTopic(message);
        UUID fridgeId = fridgeIdOf(topic);
        if (fridgeId == null) {
            metrics.rejected("ingest", InvalidReadingException.BAD_KEY);
            log.warn("MQTT message on a topic without a fridge id: dropped");
            acknowledge(ack);
            return;
        }
        worker = Thread.currentThread();
        try {
            RawReading reading = new RawReading(fridgeId, (byte[]) message.getPayload());
            long delay = retryInitialMs;
            for (int attempt = 1;; attempt++) {
                try {
                    ingestion.ingest(reading);
                    break;
                } catch (InvalidReadingException e) {
                    metrics.rejected("ingest", e.code());
                    log.warn("Reading of fridge {} dropped and acknowledged: {}", fridgeId, e.code());
                    acknowledge(ack);
                    return;
                } catch (RuntimeException e) {
                    // No payload in the log. The message stays unacknowledged while this loop waits.
                    if (!running) {
                        log.warn("Stopping: reading of fridge {} left unacknowledged for redelivery", fridgeId);
                        return;
                    }
                    stalledSince.compareAndSet(0, System.currentTimeMillis());
                    retries.increment();
                    if (attempt == 1 || attempt % 10 == 0) {
                        log.warn("Reading of fridge {} not ingested (attempt {}), holding the MQTT message: {}",
                                fridgeId, attempt, e.toString());
                    }
                    if (!pause(delay)) {
                        log.warn("Interrupted: reading of fridge {} left unacknowledged for redelivery", fridgeId);
                        return;
                    }
                    delay = Math.min(retryMaxMs, delay * 2);
                }
            }
            stalledSince.set(0);
            acknowledge(ack);
        } finally {
            worker = null;
        }
    }

    /** Sleeps the delay with +-20 % jitter; false if the wait was interrupted or the service is stopping. */
    private boolean pause(long delayMs) {
        long jitter = (long) (delayMs * 0.2);
        long wait = jitter == 0 ? delayMs : delayMs - jitter + ThreadLocalRandom.current().nextLong(2 * jitter + 1);
        try {
            Thread.sleep(wait);
            return running;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void acknowledge(SimpleAcknowledgment ack) {
        if (ack == null) {
            return;
        }
        try {
            ack.acknowledge();
        } catch (RuntimeException e) {
            // The connection that delivered it is gone: the broker redelivers and the insert absorbs the duplicate.
            log.warn("MQTT acknowledgement failed, the message will be redelivered: {}", e.toString());
        }
    }

    /** {@code yawar/coldchain/<uuid>/temp} gives the uuid; anything else gives null. */
    static UUID fridgeIdOf(String topic) {
        if (topic == null) {
            return null;
        }
        String[] levels = topic.split("/", -1);
        if (levels.length != 4 || !"yawar".equals(levels[0]) || !"coldchain".equals(levels[1])
                || !"temp".equals(levels[3])) {
            return null;
        }
        try {
            return UUID.fromString(levels[2]);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public void start() {
        running = true;
    }

    /** Stops the retry loop before the adapter closes the connection, so that shutdown never waits for Kafka. */
    @Override
    public void stop() {
        running = false;
        Thread waiting = worker;
        if (waiting != null) {
            waiting.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;   // stops first, before the adapter (stop order is descending)
    }
}
