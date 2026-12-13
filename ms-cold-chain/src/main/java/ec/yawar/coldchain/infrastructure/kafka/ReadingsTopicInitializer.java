package ec.yawar.coldchain.infrastructure.kafka;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.admin.NewTopic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * Creates the readings topic as soon as Kafka answers, however late. Spring's {@code KafkaAdmin} tries once at
 * startup and, with {@code spring.kafka.admin.fail-fast=false} (a down broker must not stop the REST API from
 * starting), gives up for good: the broker has automatic topic creation off, so without this the ingestion would fail
 * for ever after a start during a Kafka outage. This runs a background thread that retries with a capped back-off and
 * ends when the topic exists; it also corrects the retention of an existing topic (KafkaAdmin's modify-topic-configs).
 */
class ReadingsTopicInitializer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ReadingsTopicInitializer.class);

    private final KafkaAdmin admin;
    private final NewTopic topic;
    private final Duration initialDelay;
    private final Duration maxDelay;
    private final AtomicBoolean done = new AtomicBoolean();
    private volatile Thread thread;
    private volatile boolean running;

    ReadingsTopicInitializer(KafkaAdmin admin, NewTopic topic, Duration initialDelay, Duration maxDelay) {
        this.admin = admin;
        this.topic = topic;
        this.initialDelay = initialDelay;
        this.maxDelay = maxDelay;
    }

    boolean created() {
        return done.get();
    }

    @Override
    public void start() {
        running = true;
        thread = Thread.ofVirtual().name("coldchain-topic-initializer").start(this::run);
    }

    private void run() {
        long delay = initialDelay.toMillis();
        for (int attempt = 1; running; attempt++) {
            try {
                admin.createOrModifyTopics(topic);
                done.set(true);
                log.info("Kafka topic {} is in place", topic.name());
                return;
            } catch (RuntimeException e) {
                if (attempt == 1 || attempt % 10 == 0) {
                    log.warn("Kafka topic {} not created yet (attempt {}), retrying: {}", topic.name(), attempt,
                            e.toString());
                }
            }
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            delay = Math.min(maxDelay.toMillis(), delay * 2);
        }
    }

    @Override
    public void stop() {
        running = false;
        Thread t = thread;
        if (t != null) {
            t.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
