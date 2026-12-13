package ec.yawar.coldchain.infrastructure.kafka;

import ec.yawar.coldchain.application.InvalidReadingException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Topic and error handling of the readings stream. Client settings (idempotent producer with acks=all, manual
 * offset commits, String keys and byte[] values) are {@code spring.kafka.*} in {@code application.yml}.
 *
 * <p>Topic creation policy: the application declares {@code coldchain.readings} and Spring's {@code KafkaAdmin} creates
 * it at startup if it is missing, with the partitions and retention below; the broker has automatic topic creation
 * off, so a typo in a topic name fails instead of creating a one-partition topic. If the broker is down at startup the
 * pod starts anyway (readiness does not depend on Kafka) and the topic is created on the next start.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReadingsTopicProperties.class)
class KafkaConfig {

    @Bean
    NewTopic readingsTopic(ReadingsTopicProperties p) {
        return TopicBuilder.name(p.name())
                .partitions(p.partitions())
                .replicas(p.replicationFactor())
                .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(p.retention().toMillis()))
                .build();
    }

    /**
     * A record that can never succeed is skipped; anything else (the database is down, a lock timeout) is retried
     * without end, 1 s growing to 30 s, so the partition waits instead of losing readings: Kafka keeps them for 7 days.
     * There is no dead-letter topic: C-09 allows no other Kafka topic.
     */
    @Bean
    CommonErrorHandler readingsErrorHandler() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000L, 2.0);
        backOff.setMaxInterval(30_000L);
        DefaultErrorHandler handler = new DefaultErrorHandler(backOff);
        handler.addNotRetryableExceptions(InvalidReadingException.class);
        return handler;
    }
}
