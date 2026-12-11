package ec.yawar.coldchain.infrastructure.mqtt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingMetrics;
import ec.yawar.coldchain.application.ReadingIngestion;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;
import org.eclipse.paho.mqttv5.client.MqttClient;
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions;
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence;
import org.eclipse.paho.mqttv5.common.MqttException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.integration.mqtt.inbound.Mqttv5PahoMessageDrivenChannelAdapter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Real Mosquitto 2.0 with a password file (no anonymous access): a message published to
 * {@code yawar/coldchain/{fridgeId}/temp} reaches the {@link ReadingIngestion} port through the shared subscription,
 * and a message published while the ingestor is away is delivered when it returns (persistent session, QoS 1).
 */
@SpringBootTest(classes = MqttIngestIT.Context.class)
@ActiveProfiles("it")
@Testcontainers
class MqttIngestIT {

    private static final String SENSOR_USER = "sensor";
    private static final String SENSOR_PASSWORD = "sensor-test-password";
    private static final String INGESTOR_USER = "ingestor";
    private static final String INGESTOR_PASSWORD = "ingestor-test-password";

    @Container
    static final GenericContainer<?> MOSQUITTO = new GenericContainer<>("eclipse-mosquitto:2.0.23")
            .withExposedPorts(1883)
            .withCopyToContainer(Transferable.of("""
                    listener 1883
                    allow_anonymous false
                    password_file /tmp/passwd
                    persistence false
                    """), "/mosquitto/config/mosquitto.conf")
            // The password file is created at start, so no credential is written in the repository.
            .withCommand("sh", "-c",
                    "mosquitto_passwd -b -c /tmp/passwd " + SENSOR_USER + " " + SENSOR_PASSWORD
                            + " && mosquitto_passwd -b /tmp/passwd " + INGESTOR_USER + " " + INGESTOR_PASSWORD
                            + " && chown mosquitto:mosquitto /tmp/passwd && chmod 600 /tmp/passwd"
                            + " && exec mosquitto -c /mosquitto/config/mosquitto.conf")
            .waitingFor(Wait.forLogMessage(".*mosquitto version 2\\.0\\.23 running.*\\n", 1));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("yawar.coldchain.mqtt.enabled", () -> "true");
        registry.add("yawar.coldchain.mqtt.server-uri", MqttIngestIT::brokerUri);
        registry.add("yawar.coldchain.mqtt.username", () -> INGESTOR_USER);
        registry.add("yawar.coldchain.mqtt.password", () -> INGESTOR_PASSWORD);
    }

    @Import({MqttIngestConfig.class, ReadingMetrics.class})
    static class Context {
        @org.springframework.context.annotation.Bean
        io.micrometer.core.instrument.MeterRegistry meterRegistry() {
            return new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        }
    }

    @MockitoBean ReadingIngestion ingestion;
    @Autowired Mqttv5PahoMessageDrivenChannelAdapter adapter;

    private static String brokerUri() {
        return "tcp://" + MOSQUITTO.getHost() + ":" + MOSQUITTO.getMappedPort(1883);
    }

    private static void publish(String topic, byte[] payload) throws MqttException {
        MqttClient sensor = new MqttClient(brokerUri(), "sensor-" + UUID.randomUUID(), new MemoryPersistence());
        try {
            MqttConnectionOptions options = new MqttConnectionOptions();
            options.setUserName(SENSOR_USER);
            options.setPassword(SENSOR_PASSWORD.getBytes(StandardCharsets.UTF_8));
            sensor.connect(options);
            sensor.publish(topic, payload, 1, false);
            sensor.disconnect();
        } finally {
            sensor.close();
        }
    }

    private static boolean isReading(RawReading reading, UUID fridge, byte[] payload) {
        return reading.fridgeId().equals(fridge) && Arrays.equals(reading.payload(), payload);
    }

    @Test
    void aMessageOnTheDocumentedTopicReachesThePort() throws Exception {
        UUID fridge = UUID.randomUUID();
        byte[] payload = "{\"ts\":\"2026-12-11T10:00:00Z\",\"t\":4.2}".getBytes(StandardCharsets.UTF_8);

        publish("yawar/coldchain/" + fridge + "/temp", payload);

        verify(ingestion, timeout(10_000)).ingest(argThat(reading -> isReading(reading, fridge, payload)));
    }

    @Test
    void aMessagePublishedWhileTheIngestorIsAwayIsDeliveredWhenItReturns() throws Exception {
        UUID fridge = UUID.randomUUID();
        byte[] payload = "while-away".getBytes(StandardCharsets.UTF_8);

        adapter.stop();
        try {
            publish("yawar/coldchain/" + fridge + "/temp", payload);
        } finally {
            adapter.start();
        }

        verify(ingestion, timeout(10_000)).ingest(argThat(reading -> isReading(reading, fridge, payload)));
    }

    @Test
    void theBrokerRefusesClientsWithoutCredentials() throws Exception {
        MqttClient anonymous = new MqttClient(brokerUri(), "anonymous-" + UUID.randomUUID(), new MemoryPersistence());
        try {
            MqttConnectionOptions options = new MqttConnectionOptions();
            options.setConnectionTimeout((int) Duration.ofSeconds(5).toSeconds());

            assertThatThrownBy(() -> anonymous.connect(options)).isInstanceOf(MqttException.class);
            assertThat(anonymous.isConnected()).isFalse();
        } finally {
            anonymous.close();
        }
    }
}
