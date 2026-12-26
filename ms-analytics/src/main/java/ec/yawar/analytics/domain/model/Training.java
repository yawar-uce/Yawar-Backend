package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.forecast.Accuracy;
import ec.yawar.analytics.domain.forecast.Backtest;
import ec.yawar.analytics.domain.forecast.DemandSeries;
import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.ForecastStrategy;
import ec.yawar.analytics.domain.forecast.Forecaster;
import ec.yawar.analytics.domain.forecast.SeriesForecast;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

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

    /** Fits every series, each with the method that did best before the weeks that measure it. */
    public static TrainedModel train(List<DemandSeries> histories, LocalDate lastWeek) {
        return fit(histories, lastWeek, series -> new Forecaster().forecast(series.history()));
    }

    /**
     * The methods of {@code current} fitted to the history of today: what the current model says now, when a new one
     * did not replace it. A series the current model could not forecast stays without forecast.
     */
    public static TrainedModel refit(TrainedModel current, List<DemandSeries> histories, LocalDate lastWeek) {
        return fit(histories, lastWeek, series -> {
            ModelSeries known = current.series(series.bloodType(), series.component());
            ForecastMethod method = known == null ? null : known.forecast().method();
            return new Forecaster().forecast(series.history(), method);
        });
    }

    /**
     * True when {@code candidate} must replace {@code current}: there is no current model, or the candidate forecasts
     * a series the current one cannot, or its absolute error over the backtest weeks of every series is strictly
     * smaller than that of the methods of the current model over those same weeks.
     */
    public static boolean improves(TrainedModel candidate, TrainedModel current, List<DemandSeries> histories) {
        if (current == null) {
            return true;
        }
        double ofCandidate = 0;
        double ofCurrent = 0;
        for (DemandSeries history : histories) {
            ModelSeries fresh = candidate.series(history.bloodType(), history.component());
            if (fresh == null || fresh.forecast().status() != ForecastStatus.OK) {
                continue;
            }
            ModelSeries known = current.series(history.bloodType(), history.component());
            ForecastMethod method = known == null ? null : known.forecast().method();
            if (method == null) {
                return true;
            }
            int weeks = fresh.forecast().backtestWeeks();
            ForecastStrategy strategy = Forecaster.strategy(method);
            if (weeks == 0 || history.units().size() - weeks < strategy.minimumWeeks()) {
                continue;
            }
            ofCandidate += fresh.forecast().accuracy().absoluteError();
            ofCurrent += Backtest.run(strategy, history.history(), weeks).accuracy().absoluteError();
        }
        return ofCandidate < ofCurrent;
    }

    private static TrainedModel fit(List<DemandSeries> histories, LocalDate lastWeek,
            Function<DemandSeries, SeriesForecast> forecaster) {
        List<ModelSeries> series = new ArrayList<>(histories.size());
        List<Accuracy> measured = new ArrayList<>();
        LocalDate firstWeek = null;
        int weeksUsed = 0;
        int backtestWeeks = 0;
        for (DemandSeries history : histories) {
            SeriesForecast forecast = forecaster.apply(history);
            List<Double> units = history.units();
            series.add(new ModelSeries(history.bloodType(), history.component(), lastWeek, forecast,
                    units.subList(Math.max(0, units.size() - ModelSeries.HISTORY_WEEKS), units.size())));
            if (forecast.accuracy() != null) {
                measured.add(forecast.accuracy());
            }
            firstWeek = history.firstWeek() == null ? firstWeek : history.firstWeek();
            weeksUsed = Math.max(weeksUsed, forecast.weeksUsed());
            backtestWeeks = Math.max(backtestWeeks, forecast.backtestWeeks());
        }
        return new TrainedModel(firstWeek, lastWeek, weeksUsed, backtestWeeks,
                measured.isEmpty() ? null : Accuracy.together(measured), series);
    }
}
