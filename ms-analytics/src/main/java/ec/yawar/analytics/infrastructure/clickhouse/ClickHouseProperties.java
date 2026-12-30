package ec.yawar.analytics.infrastructure.clickhouse;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where ClickHouse is and who the service is there. Everything comes from the environment; the password has no default.
 *
 * @param url            HTTP interface, e.g. {@code http://localhost:8123}
 * @param database       the database of the service
 * @param user           its own account, never {@code default}
 * @param password       its password
 * @param connectTimeout the longest wait for a connection (YAW-DOC-07 §9.4: 2 s)
 * @param queryTimeout   the longest wait for an answer (5 s)
 */
@ConfigurationProperties("yawar.analytics.clickhouse")
public record ClickHouseProperties(String url, String database, String user, String password, Duration connectTimeout,
                                   Duration queryTimeout) {
}
