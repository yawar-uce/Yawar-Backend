package ec.yawar.analytics.infrastructure.messaging;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How the events are read ({@code yawar.analytics.ingestion}).
 *
 * @param batchSize      events in a batch at most; also the messages the broker hands over before an acknowledgement,
 *                       so it bounds what the service holds in memory
 * @param batchWait      a batch that is not full is handed over after this time
 * @param retryDelay     the wait before reading again when the batch could not be stored
 * @param confirmTimeout the wait for the broker to confirm a message put aside
 */
@ConfigurationProperties("yawar.analytics.ingestion")
public record IngestionProperties(
        @DefaultValue("500") int batchSize,
        @DefaultValue("1s") Duration batchWait,
        @DefaultValue("5s") Duration retryDelay,
        @DefaultValue("5s") Duration confirmTimeout) {

    public IngestionProperties {
        if (batchSize < 1 || batchSize > 10_000) {
            throw new IllegalArgumentException("yawar.analytics.ingestion.batch-size must be between 1 and 10000");
        }
        if (batchWait.isNegative() || batchWait.isZero() || retryDelay.isNegative() || confirmTimeout.isNegative()
                || confirmTimeout.isZero()) {
            throw new IllegalArgumentException("the times of yawar.analytics.ingestion must be positive");
        }
    }
}
