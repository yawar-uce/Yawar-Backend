package ec.yawar.analytics.domain.indicators;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The indicators of one period.
 *
 * @param updatedAt when the newest event of the dataset was stored; null without data
 * @param dataSince since when there are data; null without data
 * @param pointId   the point that was asked for; null for the whole network
 */
public record Dashboard(Dataset dataset, Period period, Instant updatedAt, Instant dataSince, UUID pointId,
        Stock stock, Donations donations, Expiry expiry, Demand demand, Alerts alerts, Campaigns campaigns) {

    /** Donations recorded in the period. */
    public record Donations(long total, List<WeekCount> byWeek) {

        public Donations {
            byWeek = List.copyOf(byWeek);
        }

        /** Every week that touches the period, the oldest first; a week without donations has 0. */
        public static Donations of(Period period, Map<LocalDate, Long> countByWeek) {
            List<WeekCount> weeks = period.weeks().stream()
                    .map(week -> new WeekCount(week, countByWeek.getOrDefault(week, 0L))).toList();
            return new Donations(weeks.stream().mapToLong(WeekCount::count).sum(), weeks);
        }
    }

    public record WeekCount(LocalDate weekStart, long count) {
    }

    /**
     * How many of the units whose life ended in the period ended by expiring.
     *
     * @param ended units delivered, discarded or expired in the period
     * @param rate  {@code expired / ended}; null when nothing ended
     */
    public record Expiry(long expired, long ended, Double rate) {

        public static Expiry of(long expired, long ended) {
            return new Expiry(expired, ended, ended == 0 ? null : (double) expired / ended);
        }
    }

    /**
     * What the hospitals asked for, and how long the deliveries took.
     *
     * @param delivered requests delivered in the period whose creation is also known
     */
    public record Demand(long requests, long units, List<WeekUnits> byWeek, long delivered,
            Double medianHoursToDelivery, Double p90HoursToDelivery) {

        public Demand {
            byWeek = List.copyOf(byWeek);
        }

        /** Every week that touches the period; a week without requests has 0. The hours are null without deliveries. */
        public static Demand of(Period period, long requests, Map<LocalDate, Long> unitsByWeek, long delivered,
                Double medianHours, Double p90Hours) {
            List<WeekUnits> weeks = period.weeks().stream()
                    .map(week -> new WeekUnits(week, unitsByWeek.getOrDefault(week, 0L))).toList();
            boolean any = delivered > 0;
            return new Demand(requests, weeks.stream().mapToLong(WeekUnits::units).sum(), weeks, delivered,
                    any ? medianHours : null, any ? p90Hours : null);
        }
    }

    public record WeekUnits(LocalDate weekStart, long units) {
    }

    public record Alerts(long stockCritical, long excursions) {
    }

    /**
     * @param masked true when some campaign published one of its totals as "fewer than 5": that total was added as 0,
     *               so the sums are a lower bound
     */
    public record Campaigns(long launched, long closed, long invited, long appointments, long donations,
            boolean masked) {
    }
}
