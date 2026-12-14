package ec.yawar.coldchain.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.awaitility.Awaitility;
import org.eclipse.paho.mqttv5.client.IMqttToken;
import org.eclipse.paho.mqttv5.client.MqttCallback;
import org.eclipse.paho.mqttv5.client.MqttClient;
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions;
import org.eclipse.paho.mqttv5.client.MqttDisconnectResponse;
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence;
import org.eclipse.paho.mqttv5.common.MqttException;
import org.eclipse.paho.mqttv5.common.MqttMessage;
import org.eclipse.paho.mqttv5.common.packet.MqttProperties;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import java.nio.file.Path;

/**
 * The simulator against the Mosquitto of the repository (its mosquitto.conf and entrypoint, so the ACL is the real one):
 * with the sensor account it can write {@code yawar/coldchain/{id}/temp}, and what arrives is what the ingestor
 * parses.
 */
@Testcontainers
class SimulatorMqttIT {

    private static final String INGESTOR = "ingestor";
    private static final String INGESTOR_PASSWORD = "ingestor-it-password";
    private static final String SENSOR = "sensor";
    private static final String SENSOR_PASSWORD = "sensor-it-password";

    @Container
    static final GenericContainer<?> MOSQUITTO = new GenericContainer<>("eclipse-mosquitto:2.0.23")
            .withExposedPorts(1883)
            .withEnv("MQTT_INGESTOR_USER", INGESTOR).withEnv("MQTT_INGESTOR_PASSWORD", INGESTOR_PASSWORD)
            .withEnv("MQTT_SENSOR_USER", SENSOR).withEnv("MQTT_SENSOR_PASSWORD", SENSOR_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("..", "deploy", "local", "mosquitto", "mosquitto.conf").toAbsolutePath().normalize()),
                    "/mosquitto/config/mosquitto.conf")
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("..", "deploy", "local", "mosquitto", "mosquitto-entrypoint.sh").toAbsolutePath().normalize(),
                    0755), "/opt/yawar/mosquitto-entrypoint.sh")
            .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/bin/sh", "/opt/yawar/mosquitto-entrypoint.sh"))
            .waitingFor(Wait.forListeningPort());

    /** The temperature of a payload whose shape was just checked: what follows the key, up to the closing brace. */
    private static double temperatureOf(String payload) {
        String key = "\"temperature\":";
        return Double.parseDouble(payload.substring(payload.indexOf(key) + key.length(), payload.length() - 1));
    }

    private static String url() {
        return "tcp://" + MOSQUITTO.getHost() + ":" + MOSQUITTO.getMappedPort(1883);
    }

    private static SimulatorConfig config(Scenario scenario, int fridges, String user, String password) {
        return new SimulatorConfig(url(), user, password, SimulatorConfig.derivedIds(11, fridges), 20.0, 11, scenario,
                fridges, Duration.ZERO, Duration.ofSeconds(3600), 2, 6, 2.5, 1.5, Duration.ZERO);
    }

    /** The ingestor account listens to everything the sensors publish. */
    private static MqttClient listener(Map<String, List<String>> received) throws MqttException {
        MqttClient client = new MqttClient(url(), "it-listener-" + UUID.randomUUID(), new MemoryPersistence());
        client.setCallback(new MqttCallback() {
            @Override
            public void disconnected(MqttDisconnectResponse response) {
            }

            @Override
            public void mqttErrorOccurred(MqttException exception) {
            }

            @Override
            public void messageArrived(String topic, MqttMessage message) {
                received.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>())
                        .add(new String(message.getPayload(), StandardCharsets.UTF_8));
            }

            @Override
            public void deliveryComplete(IMqttToken token) {
            }

            @Override
            public void connectComplete(boolean reconnect, String serverURI) {
            }

            @Override
            public void authPacketArrived(int reasonCode, MqttProperties properties) {
            }
        });
        MqttConnectionOptions options = new MqttConnectionOptions();
        options.setUserName(INGESTOR);
        options.setPassword(INGESTOR_PASSWORD.getBytes(StandardCharsets.UTF_8));
        client.connect(options);
        client.subscribe("yawar/coldchain/+/temp", 1);
        return client;
    }

    @Test
    void sensorsPublishOneStreamPerFridgeOnTheDocumentedTopic() throws Exception {
        Map<String, List<String>> received = new ConcurrentHashMap<>();
        SimulatorConfig config = config(Scenario.EXCURSION, 3, SENSOR, SENSOR_PASSWORD);
        MqttClient listener = listener(received);
        try (ReadingSink sink = new PahoReadingSink(config)) {
            SimulatorRunner runner = new SimulatorRunner(config, new ReadingGenerator(config, Instant.now()), sink);
            for (int i = 0; i < 10; i++) {
                runner.tickOnce();
            }

            Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                for (UUID fridge : config.fridgeIds()) {
                    assertThat(received.get("yawar/coldchain/" + fridge + "/temp")).hasSize(10);
                }
            });
            assertThat(runner.failed()).isZero();
            // What the ingestor parses: exactly ts and temperature, an excursion above the range maximum.
            for (String payload : received.get("yawar/coldchain/" + config.fridgeIds().get(0) + "/temp")) {
                assertThat(payload).matches("\\{\"ts\":\"[^\"]+\",\"temperature\":\\d+\\.\\d{2}\\}");
                assertThat(temperatureOf(payload)).isGreaterThanOrEqualTo(8.5);
            }
        } finally {
            listener.disconnect();
            listener.close();
        }
    }

    @Test
    void theSensorAccountReceivesNothingEvenIfItSubscribes() throws Exception {
        Map<String, List<String>> ingested = new ConcurrentHashMap<>();
        Map<String, List<String>> snooped = new ConcurrentHashMap<>();
        MqttClient ingestor = listener(ingested);
        MqttClient snooper = new MqttClient(url(), "it-snooper-" + UUID.randomUUID(), new MemoryPersistence());
        SimulatorConfig config = config(Scenario.NORMAL, 1, SENSOR, SENSOR_PASSWORD);
        try {
            snooper.setCallback(new MqttCallback() {
                public void disconnected(MqttDisconnectResponse response) {
                }

                public void mqttErrorOccurred(MqttException exception) {
                }

                public void messageArrived(String topic, MqttMessage message) {
                    snooped.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>()).add("x");
                }

                public void deliveryComplete(IMqttToken token) {
                }

                public void connectComplete(boolean reconnect, String serverURI) {
                }

                public void authPacketArrived(int reasonCode, MqttProperties properties) {
                }
            });
            MqttConnectionOptions options = new MqttConnectionOptions();
            options.setUserName(SENSOR);
            options.setPassword(SENSOR_PASSWORD.getBytes(StandardCharsets.UTF_8));
            snooper.connect(options);
            snooper.subscribe("yawar/coldchain/+/temp", 1);

            try (ReadingSink sink = new PahoReadingSink(config)) {
                SimulatorRunner runner = new SimulatorRunner(config, new ReadingGenerator(config, Instant.now()), sink);
                for (int i = 0; i < 5; i++) {
                    runner.tickOnce();
                }
            }

            // The ingestor got all five, so the broker had delivered by the time we look at the snooper.
            Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(
                    () -> assertThat(ingested.values().stream().mapToInt(List::size).sum()).isEqualTo(5));
            assertThat(snooped).isEmpty();
        } finally {
            snooper.disconnect();
            snooper.close();
            ingestor.disconnect();
            ingestor.close();
        }
    }

    @Test
    void aWrongPasswordIsRefusedAndNothingStartsPublishing() {
        SimulatorConfig config = config(Scenario.NORMAL, 1, SENSOR, "wrong");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new PahoReadingSink(config))
                .isInstanceOf(MqttException.class);
    }
}
