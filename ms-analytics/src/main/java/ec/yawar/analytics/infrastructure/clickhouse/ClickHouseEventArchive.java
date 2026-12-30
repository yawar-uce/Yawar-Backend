package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.archive.EventArchive;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.YearMonth;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The events of a month as a Parquet file that ClickHouse itself writes and reads: the service never holds the rows.
 *
 * <p>The file has every column of {@code events}, with the id as text, one row per event (the read is {@code FINAL})
 * and sorted by id, so the same month gives the same rows. The month is the partition of the table.
 */
public class ClickHouseEventArchive implements EventArchive {

    private static final String FORMAT = "Parquet";
    private static final String OF_THE_MONTH = "FROM events FINAL WHERE toYYYYMM(occurred_at) = {month:UInt32}";

    private final ClickHouse clickHouse;
    private final Duration timeout;

    /** @param timeout the longest wait for one file: longer than that of a question of the dashboard */
    public ClickHouseEventArchive(ClickHouse clickHouse, Duration timeout) {
        this.clickHouse = clickHouse;
        this.timeout = timeout;
    }

    @Override
    public long export(YearMonth month, Path target) {
        long events = count(month);
        if (events == 0) {
            return 0;
        }
        ask(() -> {
            clickHouse.download("""
                    SELECT toString(event_id) AS event_id, event_type, producer, aggregate_id, aggregate_version,
                           occurred_at, schema_version, correlation_id, known, payload, stored_at
                    %s
                    ORDER BY event_id
                    """.formatted(OF_THE_MONTH), Map.of("month", partition(month)), FORMAT, target, timeout);
            return null;
        });
        return events;
    }

    @Override
    public void restore(Path file) {
        ask(() -> {
            clickHouse.upload("events", FORMAT, file, timeout);
            return null;
        });
    }

    @Override
    public long count(YearMonth month) {
        return ask(() -> clickHouse.query("SELECT count() AS events " + OF_THE_MONTH,
                Map.of("month", partition(month)))).getFirst().get("events").asLong();
    }

    /** As the table names its partitions: 209002. */
    private static String partition(YearMonth month) {
        return String.valueOf(month.getYear() * 100 + month.getMonthValue());
    }

    private static <T> T ask(Supplier<T> question) {
        try {
            return question.get();
        } catch (ClickHouseQueryException e) {
            throw new AnalyticsUnavailableException("ClickHouse cannot answer (code " + e.code() + ")", e);
        } catch (ClickHouseException e) {
            throw new AnalyticsUnavailableException("ClickHouse is not available", e);
        }
    }
}
