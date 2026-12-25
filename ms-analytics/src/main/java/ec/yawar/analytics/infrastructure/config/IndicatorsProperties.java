package ec.yawar.analytics.infrastructure.config;

import ec.yawar.analytics.application.indicators.IndicatorsSettings;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * How the indicators are served ({@code yawar.analytics.indicators}).
 *
 * <ul>
 *   <li>{@code cache-ttl}: for how long the same question gets the same answer without asking ClickHouse again
 *       (5 s; zero turns it off). A hundred people with the dashboard open ask the same few questions.</li>
 *   <li>{@code max-concurrent-reads}: queries of the indicators that run in ClickHouse at once (8). The others wait;
 *       ClickHouse refuses queries past its own limit, and the ingestion needs room too.</li>
 *   <li>{@code read-wait}: how long a query waits for its turn before the request is answered 503 (10 s).</li>
 * </ul>
 */
@Component
@ConfigurationProperties("yawar.analytics.indicators")
public class IndicatorsProperties implements IndicatorsSettings {

    private volatile Duration cacheTtl = Duration.ofSeconds(5);
    private int maxConcurrentReads = 8;
    private volatile Duration readWait = Duration.ofSeconds(10);

    @Override
    public Duration cacheTtl() {
        return cacheTtl;
    }

    public Duration getCacheTtl() {
        return cacheTtl;
    }

    public void setCacheTtl(Duration cacheTtl) {
        if (cacheTtl == null || cacheTtl.isNegative()) {
            throw new IllegalArgumentException("yawar.analytics.indicators.cache-ttl cannot be negative");
        }
        this.cacheTtl = cacheTtl;
    }

    public int getMaxConcurrentReads() {
        return maxConcurrentReads;
    }

    public void setMaxConcurrentReads(int maxConcurrentReads) {
        if (maxConcurrentReads < 1 || maxConcurrentReads > 64) {
            throw new IllegalArgumentException("yawar.analytics.indicators.max-concurrent-reads must be 1 to 64");
        }
        this.maxConcurrentReads = maxConcurrentReads;
    }

    public Duration getReadWait() {
        return readWait;
    }

    public void setReadWait(Duration readWait) {
        if (readWait == null || readWait.isNegative()) {
            throw new IllegalArgumentException("yawar.analytics.indicators.read-wait cannot be negative");
        }
        this.readWait = readWait;
    }
}
