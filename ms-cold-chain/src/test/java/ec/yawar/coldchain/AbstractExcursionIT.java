package ec.yawar.coldchain;

import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingProcessing;
import java.nio.charset.StandardCharsets;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Excursion detection against the real database: readings go through the processor (the transaction of the consumer),
 * the rows and the outbox are read back with SQL. The fridge range is 2 to 6 degrees; the configured minimum duration
 * is 30 seconds (application.yml), so a run of 8 degrees from T to T+30s is an excursion.
 */
abstract class AbstractExcursionIT extends AbstractPipelineIT {

    /** Recent, because an excursion opens only while its newest reading is at most 15 minutes old. */
    static final Instant T = Instant.now().minus(5, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);

    protected static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired protected ReadingProcessing processing;
    @Autowired protected AmqpAdmin admin;
    @Autowired protected RabbitTemplate rabbit;

    protected UUID fridge() {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO fridge (id, location_id, component, temp_min, temp_max, label)
                VALUES (?, ?, 'RED_CELLS', 2, 6, ?)
                """).params(id, UUID.randomUUID(), "Excursion " + id).update();
        return id;
    }

    protected static RawReading raw(UUID fridge, Instant at, double temperature) {
        return new RawReading(fridge, payload(at, temperature).getBytes(StandardCharsets.UTF_8));
    }

    /** Processes one batch: what one poll of the Kafka consumer does. */
    protected void process(UUID fridge, Object... timesAndTemperatures) {
        processing.process(batch(fridge, timesAndTemperatures));
    }

    /** Pairs of (seconds after T, temperature). */
    protected static List<RawReading> batch(UUID fridge, Object... secondsAndTemperatures) {
        java.util.ArrayList<RawReading> batch = new java.util.ArrayList<>();
        for (int i = 0; i < secondsAndTemperatures.length; i += 2) {
            batch.add(raw(fridge, T.plusSeconds(((Number) secondsAndTemperatures[i]).longValue()),
                    ((Number) secondsAndTemperatures[i + 1]).doubleValue()));
        }
        return batch;
    }

    /** Readings straight into the table, with no detection: the state of a fridge before the test's concurrency. */
    protected void store(UUID fridge, long seconds, double temperature) {
        jdbc.sql("INSERT INTO reading (sensor_id, ts, temperature) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
                .params(fridge, Timestamp.from(T.plusSeconds(seconds)), temperature).update();
    }

    protected List<Map<String, Object>> excursions(UUID fridge) {
        return jdbc.sql("SELECT id, status, started_at, ended_at FROM excursion WHERE fridge_id = ? ORDER BY started_at")
                .param(fridge).query().listOfRows();
    }

    protected long outbox(String routingKey, UUID fridge) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE routing_key = ? AND payload ->> 'fridgeId' = ?")
                .params(routingKey, fridge.toString()).query(Long.class).single();
    }

    protected Instant at(long seconds) {
        return T.plusSeconds(seconds);
    }

    protected static Instant instant(Object timestamp) {
        return ((java.sql.Timestamp) timestamp).toInstant();
    }

    /**
     * Binds a fresh queue to the routing keys (the relay drops events nobody is bound to, so do it before anything
     * happens) and returns its name.
     */
    protected String bind(String... routingKeys) {
        TopicExchange topic = new TopicExchange("yawar.events", true, false);
        admin.declareExchange(topic);
        Queue queue = new Queue("coldchain-it." + UUID.randomUUID(), false, false, false);
        admin.declareQueue(queue);
        for (String key : routingKeys) {
            admin.declareBinding(BindingBuilder.bind(queue).to(topic).with(key));
        }
        return queue.getName();
    }

    /**
     * The messages about this fridge that arrive within the timeout (other tests' messages are skipped). Stops when
     * {@code expected} were found; fewer is returned, not an error, so a test can assert "exactly n" after waiting.
     */
    protected List<JsonNode> messagesOf(String queue, UUID fridge, int expected, long timeoutMillis) {
        List<JsonNode> found = new java.util.ArrayList<>();
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (found.size() < expected && System.currentTimeMillis() < deadline) {
            Message message = rabbit.receive(queue, Math.max(1, deadline - System.currentTimeMillis()));
            if (message == null) {
                break;
            }
            JsonNode body = JSON.readTree(message.getBody());
            if (fridge.toString().equals(body.at("/payload/fridgeId").asString())) {
                found.add(body);
            }
        }
        return found;
    }

    /** True when every outbox row of the fridge has been handed to the broker. */
    protected boolean allPublished(UUID fridge) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE payload ->> 'fridgeId' = ? AND published_at IS NULL")
                .param(fridge.toString()).query(Long.class).single() == 0;
    }

    /**
     * Exactly {@code expected} messages about the fridge: waits for them, waits until the relay has handed every outbox
     * row of the fridge to the broker, then looks briefly for an extra one (a duplicate would already be queued).
     */
    protected List<JsonNode> exactly(String queue, UUID fridge, int expected) {
        List<JsonNode> found = messagesOf(queue, fridge, expected, 30_000);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).until(() -> allPublished(fridge));
        found.addAll(messagesOf(queue, fridge, 1, 1_500));
        return found;
    }
}
