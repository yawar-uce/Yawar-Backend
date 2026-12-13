package ec.yawar.coldchain.infrastructure.mqtt;

import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingIngestion;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.integration.StaticMessageHeaderAccessor;
import org.springframework.integration.acks.SimpleAcknowledgment;
import org.springframework.integration.mqtt.support.MqttHeaderAccessor;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandler;

/**
 * Hands every MQTT message of {@code yawar/coldchain/{fridgeId}/temp} to the {@link ReadingIngestion} port and then,
 * only then, acknowledges it to the broker. If the port throws, the message stays unacknowledged: the broker keeps it
 * in the persistent session and, within the {@code receive-maximum} window, stops sending more (YAW-DOC-07 §7.3.5,
 * "Kafka does not respond: stop acknowledging MQTT").
 *
 * <p>A message whose topic carries no fridge id can never be ingested, so it is acknowledged and dropped with a
 * warning instead of blocking the session for ever. The payload is not looked at here.
 */
class MqttReadingHandler implements MessageHandler {

    private static final Logger log = LoggerFactory.getLogger(MqttReadingHandler.class);

    private final ReadingIngestion ingestion;

    MqttReadingHandler(ReadingIngestion ingestion) {
        this.ingestion = ingestion;
    }

    @Override
    public void handleMessage(Message<?> message) {
        SimpleAcknowledgment ack = StaticMessageHeaderAccessor.getAcknowledgment(message);
        String topic = MqttHeaderAccessor.receivedTopic(message);
        UUID fridgeId = fridgeIdOf(topic);
        if (fridgeId == null) {
            log.warn("MQTT message on topic '{}' has no fridge id: dropped", topic);
            acknowledge(ack);
            return;
        }
        try {
            ingestion.ingest(new RawReading(fridgeId, (byte[]) message.getPayload()));
        } catch (RuntimeException e) {
            // Not acknowledged: the broker keeps the message. No payload in the log.
            log.warn("Reading of fridge {} not ingested, MQTT message left unacknowledged: {}", fridgeId,
                    e.toString());
            return;
        }
        acknowledge(ack);
    }

    private static void acknowledge(SimpleAcknowledgment ack) {
        if (ack != null) {
            ack.acknowledge();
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
}
