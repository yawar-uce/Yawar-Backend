package ec.yawar.coldchain.infrastructure.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingMetrics;
import ec.yawar.coldchain.application.ReadingProcessing;
import ec.yawar.coldchain.application.ReadingStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real single-node Kafka in KRaft mode: the application declares {@code coldchain.readings}, an idempotent acks=all
 * producer publishes through the {@link ReadingStream} port, and the {@code coldchain-processor} consumer hands the
 * record to the {@link ReadingProcessing} port, committing the offset only after the port returns.
 */
@SpringBootTest(classes = KafkaReadingsIT.Context.class)
@ActiveProfiles("it")
@Testcontainers
class KafkaReadingsIT {

    private static final String TOPIC = "coldchain.readings";

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.kafka.admin.auto-create", () -> "true");
        registry.add("yawar.coldchain.kafka.consumer-enabled", () -> "true");
    }

    @Import({KafkaConfig.class, KafkaReadingStream.class, ReadingsListener.class, ReadingMetrics.class})
    @ImportAutoConfiguration(KafkaAutoConfiguration.class)
    static class Context {
        @org.springframework.context.annotation.Bean
        io.micrometer.core.instrument.MeterRegistry meterRegistry() {
            return new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        }
    }

    @MockitoBean ReadingProcessing processing;
    @Autowired ReadingStream stream;
    @Autowired KafkaTemplate<String, byte[]> template;

    private static boolean isReading(List<RawReading> batch, UUID fridge, byte[] payload) {
        return batch.stream().anyMatch(r -> r.fridgeId().equals(fridge) && Arrays.equals(r.payload(), payload));
    }

    @Test
    void theTopicHasSixPartitionsAndSevenDaysOfRetention() throws Exception {
        try (Admin admin = Admin.create(Map.<String, Object>of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            TopicDescription topic = admin.describeTopics(List.of(TOPIC)).allTopicNames().get().get(TOPIC);
            ConfigResource resource = new ConfigResource(ConfigResource.Type.TOPIC, TOPIC);
            String retention = admin.describeConfigs(Set.of(resource)).all().get().get(resource)
                    .get("retention.ms").value();

            assertThat(topic.partitions()).hasSize(6);
            assertThat(retention).isEqualTo(Long.toString(7L * 24 * 60 * 60 * 1000));
        }
    }

    @Test
    void theProducerIsIdempotentWaitsForAllReplicasAndDoesNotLinger() {
        Map<String, Object> config = template.getProducerFactory().getConfigurationProperties();

        assertThat(config).containsEntry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true")
                .containsEntry(ProducerConfig.ACKS_CONFIG, "all")
                // kafka-clients 4.x defaults to 5 ms, which caps a replica at about 170 readings/s (one send, one ack).
                .containsEntry(ProducerConfig.LINGER_MS_CONFIG, "0");
    }

    @Test
    void aPublishedReadingIsConsumedWithItsFridgeId() {
        UUID fridge = UUID.randomUUID();
        byte[] payload = "{\"t\":3.9}".getBytes(StandardCharsets.UTF_8);

        stream.publish(new RawReading(fridge, payload));

        verify(processing, timeout(20_000)).process(argThat(batch -> isReading(batch, fridge, payload)));
    }

    @Test
    void aFailedReadingIsDeliveredAgainBecauseItsOffsetWasNotCommitted() {
        UUID fridge = UUID.randomUUID();
        byte[] payload = "retry-me".getBytes(StandardCharsets.UTF_8);
        doThrow(new IllegalStateException("database down")).doNothing().when(processing)
                .process(argThat(batch -> isReading(batch, fridge, payload)));

        stream.publish(new RawReading(fridge, payload));

        verify(processing, timeout(30_000).times(2)).process(argThat(batch -> isReading(batch, fridge, payload)));
    }

    @Test
    void aRecordWithoutAFridgeKeyIsSkippedAndDoesNotBlockTheNextOne() throws Exception {
        UUID fridge = UUID.randomUUID();
        byte[] payload = "after-poison".getBytes(StandardCharsets.UTF_8);
        doNothing().when(processing).process(any());

        template.send(new ProducerRecord<>(TOPIC, "not-a-fridge", "poison".getBytes(StandardCharsets.UTF_8))).get();
        stream.publish(new RawReading(fridge, payload));

        verify(processing, timeout(20_000)).process(argThat(batch -> isReading(batch, fridge, payload)));
        verify(processing, after(1_000).times(1)).process(any());
        verify(processing, never()).process(argThat(batch -> batch.stream().anyMatch(r -> new String(r.payload()).equals("poison"))));
    }
}
