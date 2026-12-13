package ec.yawar.coldchain.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Outbound port to read the time series of one fridge. */
public interface ReadingQueries {

    /** Raw readings with {@code from <= measuredAt < to}, oldest first. */
    RawPage raw(UUID fridgeId, Instant from, Instant to, int page, int size);

    /** The 5-minute buckets of the continuous aggregate with {@code from <= bucket < to}, oldest first. */
    BucketPage fiveMinute(UUID fridgeId, Instant from, Instant to, int page, int size);

    record ReadingPoint(Instant measuredAt, double temperature) {
    }

    record BucketPoint(Instant bucket, double min, double max, double avg) {
    }

    record RawPage(List<ReadingPoint> items, int page, int size, long total) {
    }

    record BucketPage(List<BucketPoint> items, int page, int size, long total) {
    }
}
