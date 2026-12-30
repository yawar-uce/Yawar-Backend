package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.forecast.Accuracy;
import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * One page of the versions of the model of a dataset, the newest first.
 *
 * @param period the weeks the current version was trained with; null before the first training
 */
public record ModelPage(Dataset dataset, Period period, Instant updatedAt, Instant dataSince, List<Version> items,
        int page, int size, long totalItems, int totalPages) {

    public ModelPage {
        items = List.copyOf(items);
    }

    /** One version: its errors over every series together, and each series with history. */
    public record Version(int version, ModelStatus status, Instant trainedAt, UUID runId, int weeksUsed,
            int backtestWeeks, Double wape, Double mape, int mapeSkippedWeeks, Double intervalCoverage,
            List<Series> series) {

        public Version {
            series = List.copyOf(series);
        }
    }

    public record Series(String bloodType, String component, ForecastMethod method, Map<String, Double> parameters,
            int weeksUsed, Double wape, Double mape, int mapeSkippedWeeks, Double intervalCoverage) {
    }

    /**
     * @param current  the current version; null before the first training
     * @param versions the versions of this page, the newest first
     * @param total    versions of the dataset
     */
    public static ModelPage of(Dataset dataset, DataSpan span, ModelVersion current, List<ModelVersion> versions,
            int page, int size, long total) {
        Period period = current == null || current.model().firstWeek() == null ? null
                : new Period(current.model().firstWeek(), current.model().lastWeek().plusDays(6));
        return new ModelPage(dataset, period, span.updatedAt(), span.dataSince(),
                versions.stream().map(ModelPage::version).toList(), page, size, total,
                (int) ((total + size - 1) / size));
    }

    private static Version version(ModelVersion version) {
        TrainedModel model = version.model();
        Accuracy accuracy = model.accuracy();
        return new Version(version.version(), version.status(), version.trainedAt(), version.runId(),
                model.weeksUsed(), model.backtestWeeks(), accuracy == null ? null : Figures.fraction(accuracy.wape()),
                accuracy == null ? null : Figures.fraction(accuracy.mape()),
                accuracy == null ? 0 : accuracy.mapeSkippedWeeks(),
                accuracy == null ? null : Figures.fraction(accuracy.intervalCoverage()),
                model.series().stream().filter(series -> series.forecast().status() == ForecastStatus.OK)
                        .map(ModelPage::series).toList());
    }

    private static Series series(ModelSeries series) {
        Accuracy accuracy = series.forecast().accuracy();
        return new Series(series.bloodType(), series.component(), series.forecast().method(),
                new TreeMap<>(series.forecast().parameters()), series.forecast().weeksUsed(),
                accuracy == null ? null : Figures.fraction(accuracy.wape()),
                accuracy == null ? null : Figures.fraction(accuracy.mape()),
                accuracy == null ? 0 : accuracy.mapeSkippedWeeks(),
                accuracy == null ? null : Figures.fraction(accuracy.intervalCoverage()));
    }
}
