package ec.yawar.analytics.domain.indicators;

import ec.yawar.analytics.domain.forecast.ForecastStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Function;

/**
 * The available units that will probably expire before they are used.
 *
 * <p>The units leave in the order in which they expire (FEFO), as the forecast demand asks for them at a steady
 * pace. A unit is at risk when the demand forecast up to its expiry does not reach it; it then leaves no gap: the
 * next unit takes its place. Without a forecast, every unit that expires within {@link #WITHOUT_FORECAST} is at risk.
 *
 * @param period from today to the last expiry date that was looked at
 */
public record ExpiryRisk(Dataset dataset, Period period, Instant updatedAt, Instant dataSince, long totalAtRisk,
        List<Item> items) {

    /** Without a forecast, how soon a unit must expire to count as at risk (this last instant included). */
    public static final Duration WITHOUT_FORECAST = Duration.ofDays(7);

    private static final double MILLIS_PER_WEEK = Duration.ofDays(7).toMillis();

    public ExpiryRisk {
        items = List.copyOf(items);
    }

    /**
     * @param firstExpiry  local date on which the first available unit expires
     * @param weeklyDemand the forecast that was used; null without a forecast
     */
    public record Item(String bloodType, String component, long available, long unitsAtRisk, LocalDate firstExpiry,
            Double weeklyDemand, ForecastStatus forecastStatus) {

        /** @param weeklyDemand units per week; null when there is no forecast */
        public static Item of(AvailableUnits units, Double weeklyDemand, Instant now) {
            return new Item(units.bloodType(), units.component(), 0, 0, null, null, ForecastStatus.OK);
        }
    }

    /**
     * One item per blood type and component with units, sorted by units at risk (the highest first), then by blood
     * type and component.
     *
     * @param weeklyDemand the forecast of each of them, in units per week; null when there is none
     */
    public static ExpiryRisk of(Dataset dataset, DataSpan span, List<AvailableUnits> units,
            Function<AvailableUnits, Double> weeklyDemand, Instant now) {
        return new ExpiryRisk(dataset, null, null, null, 0, List.of());
    }
}
