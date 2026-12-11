package ec.yawar.coldchain.infrastructure.kafka;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The Kafka topic of the readings (C-09: Kafka carries only {@code coldchain.readings} and the CDC history).
 *
 * @param name              {@code coldchain.readings}; the key of every record is the fridge id
 * @param partitions        6 (ADR-049): up to 6 processors in the group, one partition per fridge for ever
 * @param replicationFactor 1 on the single KRaft broker of the lab; 3 on a real cluster
 * @param retention         7 days: the replay window if the processor or the database is down
 * @param publishTimeout    how long a publish waits for the broker; the producer's delivery.timeout.ms is the same value
 * @param consumerEnabled   false stops this pod from joining the {@code coldchain-processor} group
 */
@ConfigurationProperties("yawar.coldchain.kafka")
public record ReadingsTopicProperties(
        String name,
        int partitions,
        short replicationFactor,
        Duration retention,
        Duration publishTimeout,
        boolean consumerEnabled) {
}
