package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.coldchain.application.ExcursionEvents;
import ec.yawar.coldchain.application.FridgeDashboard;
import ec.yawar.coldchain.application.ReadingStore;
import ec.yawar.coldchain.application.ReadingStream;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.search.MeterNotFoundException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.eclipse.paho.mqttv5.client.MqttClient;
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions;
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence;
import org.eclipse.paho.mqttv5.common.MqttException;
import org.junit.jupiter.api.AfterAll;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.integration.mqtt.inbound.Mqttv5PahoMessageDrivenChannelAdapter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The whole pipeline against real brokers: Mosquitto 2.0 (password file, no anonymous access), Kafka (KRaft),
 * TimescaleDB and RabbitMQ, started once for every subclass (one JVM, one Spring context). A sensor is a plain MQTT
 * client with the sensor account. Tests use their own random fridge ids and never assume a delivery order.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("it")
public abstract class AbstractPipelineIT {

    private static final String RUN = UUID.randomUUID().toString();
    static final String SENSOR_USER = "sensor";
    static final String SENSOR_PASSWORD = "sensor-test-password";
    private static final String INGESTOR_USER = "ingestor";
    private static final String INGESTOR_PASSWORD = "ingestor-test-password";

    static final PostgreSQLContainer TIMESCALE = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.3-pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("coldchain_db");
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));
    /**
     * Mosquitto exactly as compose and Helm run it: the committed mosquitto.conf and entrypoint (accounts and ACL from
     * the environment, queue limits of a persistent session), so the ACL and the limits are tested too.
     */
    static final GenericContainer<?> MOSQUITTO = new GenericContainer<>("eclipse-mosquitto:2.0.23")
            .withExposedPorts(1883)
            .withEnv("MQTT_INGESTOR_USER", INGESTOR_USER)
            .withEnv("MQTT_INGESTOR_PASSWORD", INGESTOR_PASSWORD)
            .withEnv("MQTT_SENSOR_USER", SENSOR_USER)
            .withEnv("MQTT_SENSOR_PASSWORD", SENSOR_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("..", "deploy", "local", "mosquitto", "mosquitto.conf").toAbsolutePath().normalize()),
                    "/mosquitto/config/mosquitto.conf")
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("..", "deploy", "local", "mosquitto", "mosquitto-entrypoint.sh").toAbsolutePath().normalize(),
                    0755), "/opt/yawar/mosquitto-entrypoint.sh")
            .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/bin/sh", "/opt/yawar/mosquitto-entrypoint.sh"))
            .waitingFor(Wait.forListeningPort());

    static {
        // Started once and left to the Testcontainers reaper: every pipeline test class shares them.
        TIMESCALE.start();
        RABBIT.start();
        KAFKA.start();
        MOSQUITTO.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", TIMESCALE::getJdbcUrl);
        r.add("spring.datasource.username", TIMESCALE::getUsername);
        r.add("spring.datasource.password", TIMESCALE::getPassword);
        r.add("spring.rabbitmq.host", RABBIT::getHost);
        r.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        r.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        r.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
        r.add("spring.rabbitmq.virtual-host", () -> "/");
        r.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        r.add("spring.kafka.admin.auto-create", () -> "true");
        r.add("yawar.coldchain.kafka.consumer-enabled", () -> "true");
        r.add("yawar.coldchain.mqtt.enabled", () -> "true");
        r.add("yawar.coldchain.mqtt.server-uri", AbstractPipelineIT::brokerUri);
        r.add("yawar.coldchain.mqtt.username", () -> INGESTOR_USER);
        r.add("yawar.coldchain.mqtt.password", () -> INGESTOR_PASSWORD);
        // Unique per JVM: should a second context ever run against these brokers, it must not take over the persistent
        // session (client id) or split the partitions (consumer group) of the first.
        r.add("yawar.coldchain.mqtt.client-id", () -> "coldchain-it-" + RUN);
        r.add("spring.kafka.consumer.group-id", () -> "coldchain-it-" + RUN);
    }

    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoSpyBean ReadingStore readingStore;
    @MockitoSpyBean ReadingStream readingStream;
    /** Declared here, not in a subclass: a different set of spies would start a second Spring context on the same brokers. */
    @MockitoSpyBean protected ExcursionEvents excursionEvents;
    @MockitoSpyBean protected FridgeDashboard dashboardPort;
    @Autowired protected JdbcClient jdbc;
    @Autowired protected MeterRegistry meters;
    @Autowired protected Mqttv5PahoMessageDrivenChannelAdapter mqttAdapter;

    /** One sensor connection per publishing thread: Paho's in-flight accounting is not safe to share across threads. */
    private static final java.util.Map<Thread, MqttClient> SENSORS = new java.util.concurrent.ConcurrentHashMap<>();

    static String brokerUri() {
        return "tcp://" + MOSQUITTO.getHost() + ":" + MOSQUITTO.getMappedPort(1883);
    }

    private static MqttClient sensor() throws MqttException {
        MqttClient client = SENSORS.get(Thread.currentThread());
        if (client == null || !client.isConnected()) {
            client = new MqttClient(brokerUri(), "sensor-" + UUID.randomUUID(), new MemoryPersistence());
            MqttConnectionOptions options = new MqttConnectionOptions();
            options.setUserName(SENSOR_USER);
            options.setPassword(SENSOR_PASSWORD.getBytes(StandardCharsets.UTF_8));
            options.setAutomaticReconnect(true);
            client.connect(options);
            SENSORS.put(Thread.currentThread(), client);
        }
        return client;
    }

    @AfterAll
    static void closeSensors() throws MqttException {
        for (MqttClient client : SENSORS.values()) {
            try {
                if (client.isConnected()) {
                    client.disconnect();
                }
                client.close();
            } catch (MqttException ignored) {
                // a sensor that is already gone needs no cleanup
            }
        }
        SENSORS.clear();
    }

    protected static String payload(Instant ts, double temperature) {
        return "{\"ts\":\"" + ts + "\",\"temperature\":" + temperature + "}";
    }

    /** Paho's "Too many publishes in progress" (MqttException.REASON_CODE_MAX_INFLIGHT of the v3 client, 32202). */
    private static final int REASON_CODE_MAX_INFLIGHT = 32202;

    /** Publishes with QoS 1 on the documented topic and returns when the broker acknowledged the publish. */
    protected static void publish(UUID fridge, String payload) throws MqttException {
        // The client allows a few publishes in flight; right after an automatic reconnection (or when the broker is slow
        // to acknowledge) the window can be full for a moment. That is the client's own back-pressure: wait and retry.
        for (int attempt = 1;; attempt++) {
            try {
                sensor().publish("yawar/coldchain/" + fridge + "/temp", payload.getBytes(StandardCharsets.UTF_8), 1, false);
                return;
            } catch (MqttException e) {
                if (e.getReasonCode() != REASON_CODE_MAX_INFLIGHT || attempt >= 200) {
                    throw e;
                }
                try {
                    Thread.sleep(25);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    protected long readings(UUID fridge) {
        return jdbc.sql("SELECT count(*) FROM reading WHERE sensor_id = ?").param(fridge).query(Long.class).single();
    }

    protected List<Instant> timesOf(UUID fridge) {
        return jdbc.sql("SELECT ts FROM reading WHERE sensor_id = ? ORDER BY ts").param(fridge)
                .query((rs, n) -> rs.getTimestamp(1).toInstant()).list();
    }

    protected void awaitReadings(UUID fridge, long expected) {
        awaitReadings(fridge, expected, Duration.ofSeconds(30));
    }

    protected void awaitReadings(UUID fridge, long expected, Duration atMost) {
        Awaitility.await().atMost(atMost).pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> assertThat(readings(fridge)).isEqualTo(expected));
    }

    /** Freezes the real Kafka broker (docker pause): connections stay open and nothing answers, as in a hung broker. */
    protected static void pauseKafka() {
        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
    }

    protected static void resumeKafka() {
        KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
    }

    /** Counter value, or 0 if it has never been created. */
    protected double rejected(String stage, String reason) {
        try {
            return meters.get("coldchain.readings.rejected").tag("stage", stage).tag("reason", reason).counter()
                    .count();
        } catch (MeterNotFoundException e) {
            return 0;
        }
    }

    /** A reconnect with the same persistent session: whatever the ingestor left unacknowledged comes back. */
    protected void reconnectIngestor() {
        mqttAdapter.stop();
        mqttAdapter.start();
    }
}
