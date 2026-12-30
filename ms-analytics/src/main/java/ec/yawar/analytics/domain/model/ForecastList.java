package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.forecast.Accuracy;
import ec.yawar.analytics.domain.forecast.DemandSeries;
import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.Forecaster;
import ec.yawar.analytics.domain.forecast.Interval;
import ec.yawar.analytics.domain.forecast.SeriesForecast;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The forecast of the weekly demand as it is shown: one item per blood type and component, in the order of the
 * contract.
 *
 * @param period       the forecast weeks, from the Monday of the first to the Sunday of the last
 * @param modelVersion the version of the current model; null before the first training
 */
public record ForecastList(Dataset dataset, Period period, Instant updatedAt, Instant dataSince, Integer modelVersion,
        Instant trainedAt, List<Item> items) {

    public ForecastList {
        items = List.copyOf(items);
    }

    /**
     * @param baseline errors of the moving average over the same weeks; null when the method is the moving average
     *                 or there was no backtest
     */
    public record Item(String bloodType, String component, ForecastStatus status, ForecastMethod method,
            boolean shortHistory, int weeksUsed, List<Week> weeks, Double mape, int mapeSkippedWeeks, Double wape,
            Double intervalCoverage, List<WeekUnits> history, Baseline baseline) {

        public Item {
            weeks = List.copyOf(weeks);
            history = List.copyOf(history);
        }
    }

    /** What is expected of the week that starts that Monday, and its 80 % interval. */
    public record Week(LocalDate weekStart, double demand, double low, double high) {
    }

    /** What was really asked for in the week that starts that Monday. */
    public record WeekUnits(LocalDate weekStart, long units) {
    }

    public record Baseline(Double wape, Double mape, int mapeSkippedWeeks) {
    }

    /**
     * @param forecast  the forecast in force; null before the first training: then every item says that there are
     *                  not enough data, and the period is the weeks a first model would forecast
     * @param thisWeek  the Monday of the week in progress
     * @param bloodType only this blood type; null for all
     * @param component only this component; null for all
     */
    public static ForecastList of(Dataset dataset, DataSpan span, CurrentForecast forecast, LocalDate thisWeek,
            String bloodType, String component) {
        LocalDate first = forecast == null ? thisWeek : forecast.model().lastWeek().plusWeeks(1);
        Period period = new Period(first, first.plusWeeks(Forecaster.HORIZON).minusDays(1));
        List<Item> items = new ArrayList<>();
        for (String oneType : DemandSeries.BLOOD_TYPES) {
            for (String oneComponent : DemandSeries.COMPONENTS) {
                if ((bloodType == null || bloodType.equals(oneType))
                        && (component == null || component.equals(oneComponent))) {
                    ModelSeries series = forecast == null ? null : forecast.model().series(oneType, oneComponent);
                    items.add(series == null ? nothing(oneType, oneComponent) : item(series));
                }
            }
        }
        return new ForecastList(dataset, period, span.updatedAt(), span.dataSince(),
                forecast == null ? null : forecast.modelVersion(), forecast == null ? null : forecast.trainedAt(),
                items);
    }

    private static Item nothing(String bloodType, String component) {
        return new Item(bloodType, component, ForecastStatus.INSUFFICIENT_DATA, null, true, 0, List.of(), null, 0,
                null, null, List.of(), null);
    }

    private static Item item(ModelSeries series) {
        SeriesForecast forecast = series.forecast();
        List<Week> weeks = new ArrayList<>();
        for (int ahead = 1; ahead <= forecast.weeks().size(); ahead++) {
            Interval week = forecast.weeks().get(ahead - 1);
            weeks.add(new Week(series.lastWeek().plusWeeks(ahead), Figures.units(week.demand()),
                    Figures.units(week.low()), Figures.units(week.high())));
        }
        List<WeekUnits> history = new ArrayList<>();
        int known = series.history().size();
        for (int week = 0; week < known; week++) {
            history.add(new WeekUnits(series.lastWeek().minusWeeks(known - 1L - week),
                    Math.round(series.history().get(week))));
        }
        Accuracy accuracy = forecast.accuracy();
        Accuracy baseline = forecast.baseline();
        return new Item(series.bloodType(), series.component(), forecast.status(), forecast.method(),
                forecast.shortHistory(), forecast.weeksUsed(), weeks,
                accuracy == null ? null : Figures.fraction(accuracy.mape()),
                accuracy == null ? 0 : accuracy.mapeSkippedWeeks(),
                accuracy == null ? null : Figures.fraction(accuracy.wape()),
                accuracy == null ? null : Figures.fraction(accuracy.intervalCoverage()), history,
                baseline == null ? null : new Baseline(Figures.fraction(baseline.wape()),
                        Figures.fraction(baseline.mape()), baseline.mapeSkippedWeeks()));
    }
}
