package ec.yawar.analytics.domain.forecast;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The demand of one blood type and component, week after week without gaps: a week in which nothing was asked for is
 * there with zero.
 *
 * @param firstWeek the Monday of the first week; null when the dataset has no demand at all
 * @param units     the units of each week from {@code firstWeek}, the oldest first
 */
public record DemandSeries(String bloodType, String component, LocalDate firstWeek, List<Double> units) {

    /** The blood types, in the order of the contract. */
    public static final List<String> BLOOD_TYPES = List.of("O_NEG", "O_POS", "A_NEG", "A_POS", "B_NEG", "B_POS",
            "AB_NEG", "AB_POS");

    /** The components, in the order of the contract. */
    public static final List<String> COMPONENTS = List.of("WHOLE_BLOOD", "RBC", "PLASMA", "PLATELETS");

    public DemandSeries {
        units = List.copyOf(units);
    }

    /**
     * The 32 series, by blood type and component in the order of the contract. All of them start in the first week in
     * which the dataset has any demand (what happened before is not known, which is different from zero) and end in
     * {@code lastWeek}. Rows of a blood type or component that the contract does not have are left out.
     *
     * @param rows     the weeks with demand, in any order
     * @param lastWeek the Monday of the last whole week
     */
    public static List<DemandSeries> of(List<WeeklyDemand> rows, LocalDate lastWeek) {
        LocalDate first = null;
        Map<String, Double> byKey = new HashMap<>();
        for (WeeklyDemand row : rows) {
            if (row.weekStart().isAfter(lastWeek) || !BLOOD_TYPES.contains(row.bloodType())
                    || !COMPONENTS.contains(row.component())) {
                continue;
            }
            byKey.merge(key(row.bloodType(), row.component(), row.weekStart()), (double) row.units(), Double::sum);
            if (first == null || row.weekStart().isBefore(first)) {
                first = row.weekStart();
            }
        }
        int weeks = first == null ? 0 : (int) ChronoUnit.WEEKS.between(first, lastWeek) + 1;
        List<DemandSeries> series = new ArrayList<>(BLOOD_TYPES.size() * COMPONENTS.size());
        for (String bloodType : BLOOD_TYPES) {
            for (String component : COMPONENTS) {
                List<Double> units = new ArrayList<>(weeks);
                for (int week = 0; week < weeks; week++) {
                    units.add(byKey.getOrDefault(key(bloodType, component, first.plusWeeks(week)), 0.0));
                }
                series.add(new DemandSeries(bloodType, component, first, units));
            }
        }
        return series;
    }

    /** The units as the forecast methods take them. */
    public double[] history() {
        return units.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static String key(String bloodType, String component, LocalDate week) {
        return bloodType + '|' + component + '|' + week;
    }
}
