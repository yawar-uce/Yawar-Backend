package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.forecast.DemandSeries;
import java.time.LocalDate;
import java.util.List;

/**
 * Training: fitting every series of a dataset, and deciding whether what came out replaces the current model.
 *
 * <p>A model is, per series, the method that forecasts it. A new model replaces the current one only if it is better
 * over the SAME weeks: the methods of the current model are fitted again to the history of today and measured with
 * the same backtest, week by week, as the new ones. The same history therefore never replaces a model by itself.
 */
public final class Training {

    private Training() {
    }

    /** Fits every series, each with the method that does best in its own backtest. */
    public static TrainedModel train(List<DemandSeries> histories, LocalDate lastWeek) {
        return new TrainedModel(null, lastWeek, 0, 0, null, List.of());
    }

    /**
     * The methods of {@code current} fitted to the history of today: what the current model says now, when a new one
     * did not replace it. A series the current model could not forecast stays without forecast.
     */
    public static TrainedModel refit(TrainedModel current, List<DemandSeries> histories, LocalDate lastWeek) {
        return new TrainedModel(null, lastWeek, 0, 0, null, List.of());
    }

    /**
     * True when {@code candidate} must replace {@code current}: there is no current model, or the candidate forecasts
     * a series the current one cannot, or its absolute error over the backtest weeks of every series is strictly
     * smaller than that of the methods of the current model over those same weeks.
     */
    public static boolean improves(TrainedModel candidate, TrainedModel current, List<DemandSeries> histories) {
        return false;
    }
}
