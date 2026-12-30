package ec.yawar.analytics.infrastructure.clickhouse;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/** Part of {@code /health/ready}: the service is not ready while ClickHouse does not answer. */
class ClickHouseHealthIndicator implements HealthIndicator {

    private final ClickHouse clickHouse;

    ClickHouseHealthIndicator(ClickHouse clickHouse) {
        this.clickHouse = clickHouse;
    }

    @Override
    public Health health() {
        return clickHouse.ping() ? Health.up().build() : Health.down().build();
    }
}
