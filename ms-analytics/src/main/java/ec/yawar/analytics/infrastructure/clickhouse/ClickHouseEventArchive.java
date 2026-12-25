package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.archive.EventArchive;
import java.nio.file.Path;
import java.time.Duration;
import java.time.YearMonth;

/** The events of a month as a Parquet file that ClickHouse itself writes and reads. */
public class ClickHouseEventArchive implements EventArchive {

    public ClickHouseEventArchive(ClickHouse clickHouse, Duration timeout) {
    }

    @Override
    public long export(YearMonth month, Path target) {
        return 0;
    }

    @Override
    public void restore(Path file) {
    }

    @Override
    public long count(YearMonth month) {
        return -1;
    }
}
