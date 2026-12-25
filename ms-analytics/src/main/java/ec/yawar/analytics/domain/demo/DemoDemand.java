package ec.yawar.analytics.domain.demo;

import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Fictitious weekly demand of a blood network, to show the forecast while the real history is short. The same seed
 * and the same last week always give the same figures.
 *
 * <p>Each blood type and component has a share of what the network asks for. The expected demand of a week is that
 * share of a base that grows every year (trend), times a factor that repeats every year (seasonality: more in the
 * second half of the year, a peak in December, fewer in the weeks of Carnival); what is asked for is that expectation
 * plus noise, never negative. A rare series (AB negative whole blood) has many weeks of zero, as in a real network.
 *
 * <p>The figures are not tuned to make any forecast look good.
 */
public final class DemoDemand {

    /** Three years: Holt-Winters needs two whole years after the eight weeks of the backtest are set aside. */
    public static final int WEEKS = 156;

    /** Units the whole network asks for in the first week, before trend, season and noise. */
    static final double BASE_UNITS_PER_WEEK = 600;

    /** Growth of the demand per year. */
    static final double YEARLY_GROWTH = 0.06;

    /** How much wider than a Poisson count the noise is. */
    static final double DISPERSION = 1.3;

    /** Share of each blood type in the demand, plausible for Ecuador (O positive is by far the most common). */
    static final Map<String, Double> BLOOD_TYPE_SHARE = shares("O_POS", 0.70, "A_POS", 0.17, "B_POS", 0.07,
            "O_NEG", 0.03, "AB_POS", 0.015, "A_NEG", 0.01, "B_NEG", 0.004, "AB_NEG", 0.001);

    /** Share of each component. */
    static final Map<String, Double> COMPONENT_SHARE = shares("RBC", 0.55, "PLASMA", 0.22, "PLATELETS", 0.18,
            "WHOLE_BLOOD", 0.05);

    private DemoDemand() {
    }

    /**
     * {@link #WEEKS} weeks that end in {@code lastWeek}, for every blood type and component: by blood type, then
     * component, then week.
     *
     * @param lastWeek any day of the last week to generate
     */
    public static List<WeeklyDemand> generate(long seed, LocalDate lastWeek) {
        LocalDate last = lastWeek.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate first = last.minusWeeks(WEEKS - 1L);
        // One generator, read in a fixed order: the figures depend on the seed and on nothing else.
        Random random = new Random(seed);
        List<WeeklyDemand> demand = new ArrayList<>(WEEKS * BLOOD_TYPE_SHARE.size() * COMPONENT_SHARE.size());
        BLOOD_TYPE_SHARE.forEach((bloodType, typeShare) -> COMPONENT_SHARE.forEach((component, componentShare) -> {
            for (int week = 0; week < WEEKS; week++) {
                LocalDate monday = first.plusWeeks(week);
                double mean = expected(week, monday) * typeShare * componentShare;
                double noisy = mean + random.nextGaussian() * Math.sqrt(mean) * DISPERSION;
                demand.add(new WeeklyDemand(monday, bloodType, component, Math.max(0, Math.round(noisy))));
            }
        }));
        return demand;
    }

    /** What the network is expected to ask for in a week, as a factor of the base: the same every year. */
    static double season(LocalDate monday) {
        int weekOfYear = (monday.getDayOfYear() - 1) / 7;
        double wave = 0.12 * Math.sin(2 * Math.PI * (weekOfYear - 20) / 52.0);
        double december = weekOfYear >= 48 ? 0.15 : 0;
        double carnival = weekOfYear >= 6 && weekOfYear <= 8 ? -0.10 : 0;
        return 1 + wave + december + carnival;
    }

    /** The expected units of the whole network in the n-th week (from 0), without noise. */
    static double expected(int week, LocalDate monday) {
        return BASE_UNITS_PER_WEEK * Math.pow(1 + YEARLY_GROWTH, week / 52.0) * season(monday);
    }

    private static Map<String, Double> shares(Object... namesAndShares) {
        Map<String, Double> shares = new LinkedHashMap<>();
        for (int i = 0; i < namesAndShares.length; i += 2) {
            shares.put((String) namesAndShares[i], (Double) namesAndShares[i + 1]);
        }
        return java.util.Collections.unmodifiableMap(shares);
    }
}
