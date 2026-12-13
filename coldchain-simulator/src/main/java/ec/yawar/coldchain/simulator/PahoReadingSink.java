package ec.yawar.coldchain.simulator;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.eclipse.paho.mqttv5.client.MqttClient;
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions;
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence;
import org.eclipse.paho.mqttv5.common.MqttException;

/**
 * MQTT 5 over Eclipse Paho, QoS 1: the same protocol and topic as a real sensor ({@code yawar/coldchain/{id}/temp}),
 * with the sensor account, which the broker allows to write that topic and nothing else. One client, used by one
 * thread: Paho does not share its in-flight window safely between threads.
 */
public final class PahoReadingSink implements ReadingSink {

    private final MqttClient client;

    public PahoReadingSink(SimulatorConfig config) throws MqttException {
        client = new MqttClient(config.mqttUrl(), "coldchain-simulator-" + UUID.randomUUID(), new MemoryPersistence());
        MqttConnectionOptions options = new MqttConnectionOptions();
        if (!config.mqttUser().isBlank()) {
            options.setUserName(config.mqttUser());
            options.setPassword(config.mqttPassword().getBytes(StandardCharsets.UTF_8));
        }
        options.setAutomaticReconnect(true);
        options.setAutomaticReconnectDelay(1, 30);
        options.setConnectionTimeout(5);
        options.setCleanStart(true);
        client.connect(options);
    }

    @Override
    public void publish(UUID fridgeId, String payload) throws MqttException {
        client.publish("yawar/coldchain/" + fridgeId + "/temp", payload.getBytes(StandardCharsets.UTF_8), 1, false);
    }

    @Override
    public void close() throws MqttException {
        try {
            if (client.isConnected()) {
                client.disconnect();
            }
        } finally {
            client.close();
        }
    }
}
