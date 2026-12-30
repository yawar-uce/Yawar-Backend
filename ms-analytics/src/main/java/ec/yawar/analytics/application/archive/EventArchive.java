package ec.yawar.analytics.application.archive;

import java.nio.file.Path;
import java.time.YearMonth;

/**
 * The events of the history as archive files. A month is that of the instant the events carry, in UTC, as the history
 * keeps them.
 *
 * @throws ec.yawar.analytics.application.indicators.AnalyticsUnavailableException the history cannot be read or
 *                                                                                written now (every method)
 */
public interface EventArchive {

    /** Writes the events of the month to the file, each one once; returns how many. With none, it writes nothing. */
    long export(YearMonth month, Path target);

    /** Puts the events of the file back; those that are still there stay as one. */
    void restore(Path file);

    /** How many events of that month the history has. */
    long count(YearMonth month);
}
