package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
        return new ModelPage(dataset, null, null, null, List.of(), 0, 0, 0, 0);
    }
}
