package ec.yawar.coldchain.infrastructure.mqtt;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * Shows at {@code /health} whether the ingestor is holding a reading because the stream (Kafka) does not answer. It
 * stays UP on purpose and is in neither the liveness nor the readiness group: with Kafka down the REST API still
 * answers, and a restart or a removal from the Service would not help. Alert on the gauge
 * {@code coldchain.ingest.publish.stalled.seconds} instead.
 */
class IngestHealthIndicator implements HealthIndicator {

    private final MqttReadingHandler handler;

    IngestHealthIndicator(MqttReadingHandler handler) {
        this.handler = handler;
    }

    @Override
    public Health health() {
        return Health.up().withDetail("publishRetrying", handler.retrying())
                .withDetail("stalledSeconds", handler.stalledSeconds()).build();
    }
}
