package ec.yawar.analytics.application.archive;

import java.time.YearMonth;

/**
 * @param name   the name of its file in the store
 * @param events how many events of the month are in the file (after archiving) or in the history (after restoring)
 */
public record ArchivedMonth(YearMonth month, String name, long events) {
}
