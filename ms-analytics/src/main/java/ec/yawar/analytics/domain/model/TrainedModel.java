package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.forecast.Accuracy;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import java.time.LocalDate;
import java.util.List;

/**
 * The result of fitting every series of a dataset.
 *
 * @param firstWeek     the Monday of the first week of history; null without history
 * @param lastWeek      the Monday of the last whole week
 * @param weeksUsed     weeks of history of the longest series
 * @param backtestWeeks weeks of the backtest (8, fewer with a short history, 0 without backtest)
 * @param accuracy      the errors over every series together; null when no series had a backtest
 * @param series        the 32 series, in the order of the contract
 */
public record TrainedModel(LocalDate firstWeek, LocalDate lastWeek, int weeksUsed, int backtestWeeks,
        Accuracy accuracy, List<ModelSeries> series) {

    public TrainedModel {
        series = List.copyOf(series);
    }

    /** False when no series has four weeks of history: there is nothing to make a version of. */
    public boolean hasData() {
        return series.stream().anyMatch(one -> one.forecast().status() == ForecastStatus.OK);
    }

    /** The series of that blood type and component; null when the model does not have it. */
    public ModelSeries series(String bloodType, String component) {
        return series.stream().filter(one -> one.is(bloodType, component)).findFirst().orElse(null);
    }
}
