package ec.yawar.e2e;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;
import org.eclipse.paho.mqttv5.client.MqttClient;
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions;
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence;
import org.eclipse.paho.mqttv5.common.MqttException;

/**
 * A fridge sensor of the tests: MQTT 5, QoS 1, the sensor account, topic {@code yawar/coldchain/{fridgeId}/temp}, the
 * payload of the documented contract ({@code ts} and {@code temperature}, nothing else).
 *
 * <p>Why the test publishes itself instead of running the simulator container: the simulator draws its readings from a
 * seeded generator and stamps them with its own clock, so a test could not say which reading is out of range at which
 * instant, nor tell how many it sent. Here each reading has a timestamp and a value chosen by the test, so the excursion
 * (its start, the allowed time, the recovery) is exact and the expected counts are known. The simulator is what the
 * load tests drive, where only totals matter.
 *
 * <p>{@link #publish} returns when the broker has acknowledged the message (QoS 1), not when ms-cold-chain stored it.
 */
final class MqttSensor implements AutoCloseable {

    private final MqttClient client;

    MqttSensor(ColdChainConfig config) throws MqttException {
        client = new MqttClient(config.mqttUrl(), "e2e-sensor-" + UUID.randomUUID(), new MemoryPersistence());
        MqttConnectionOptions options = new MqttConnectionOptions();
        options.setUserName(config.mqttUser());
        options.setPassword(config.mqttPassword().getBytes(StandardCharsets.UTF_8));
        options.setCleanStart(true);
        options.setConnectionTimeout(5);
        client.connect(options);
    }

    /** One reading. The instant is cut to milliseconds, so the test can compare it with what the API returns. */
    void publish(String fridgeId, Instant measuredAt, double temperature) throws MqttException {
        String payload = String.format(Locale.ROOT, "{\"ts\":\"%s\",\"temperature\":%s}",
                measuredAt.truncatedTo(ChronoUnit.MILLIS), temperature);
        client.publish("yawar/coldchain/" + fridgeId + "/temp", payload.getBytes(StandardCharsets.UTF_8), 1, false);
    }

    @Override
    public void close() {
        try {
            if (client.isConnected()) {
                client.disconnect();
            }
            client.close();
        } catch (MqttException e) {
            // Nothing is lost: every reading was acknowledged when it was published.
        }
    }
}
