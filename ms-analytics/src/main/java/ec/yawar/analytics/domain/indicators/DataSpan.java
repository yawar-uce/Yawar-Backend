package ec.yawar.analytics.domain.indicators;

import java.time.Instant;

/**
 * What is known of a dataset: since when there are data, and when the newest event was stored. Both are null while
 * there are no data at all. Before {@code dataSince} nothing is known, which is different from zero.
 */
public record DataSpan(Instant dataSince, Instant updatedAt) {

    public static DataSpan nothing() {
        return new DataSpan(null, null);
    }
}
