package ec.yawar.coldchain.infrastructure.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.TopicConfig;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Kafka is down when the service starts ({@code spring.kafka.admin.fail-fast=false}, so the pod starts anyway): the
 * topic must still be created when the broker comes back, because the broker has automatic creation off. The REAL
 * broker is frozen (docker pause) while the initializer starts and resumed later.
 */
@Testcontainers
class ReadingsTopicInitializerIT {

    private static final String TOPIC = "coldchain.readings";

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));

    @Test
    void theTopicIsCreatedWhenKafkaComesBackAfterTheServiceStartedWithoutIt() {
        NewTopic topic = TopicBuilder.name(TOPIC).partitions(6).replicas(1)
                .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(Duration.ofDays(7).toMillis())).build();
        KafkaAdmin admin = new KafkaAdmin(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 2_000,
                AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 3_000));
        admin.setOperationTimeout(3);
        admin.setFatalIfBrokerNotAvailable(false);
        ReadingsTopicInitializer initializer = new ReadingsTopicInitializer(admin, topic, Duration.ofMillis(200),
                Duration.ofSeconds(1));

        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            initializer.start();
            Awaitility.await().pollDelay(Duration.ofSeconds(4)).atMost(Duration.ofSeconds(8))
                    .untilAsserted(() -> assertThat(initializer.created()).isFalse());
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }

        try {
            Awaitility.await().atMost(Duration.ofSeconds(60)).until(initializer::created);
            try (Admin client = Admin.create(Map.<String, Object>of(
                    AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
                assertThat(client.describeTopics(List.of(TOPIC)).allTopicNames().get().get(TOPIC).partitions())
                        .hasSize(6);
                ConfigResource resource = new ConfigResource(ConfigResource.Type.TOPIC, TOPIC);
                assertThat(client.describeConfigs(Set.of(resource)).all().get().get(resource).get("retention.ms")
                        .value()).isEqualTo(Long.toString(Duration.ofDays(7).toMillis()));
            }
        } catch (Exception e) {
            throw new AssertionError(e);
        } finally {
            initializer.stop();
        }
    }
}
