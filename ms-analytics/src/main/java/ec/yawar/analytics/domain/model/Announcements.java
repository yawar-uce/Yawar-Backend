package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.forecast.Accuracy;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.Interval;
import ec.yawar.analytics.domain.indicators.AvailableUnits;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.publication.Publication;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What a training tells the other services, as docs/asyncapi/ms-analytics.yaml describes it. No message says anything
 * of a person: only blood types of units and requests, weeks and counts.
 */
public final class Announcements {

    public static final String FORECAST_UPDATED = "analytics.forecast.updated";
    public static final String SHORTAGE_PREDICTED = "analytics.shortage.predicted";

    private Announcements() {
    }

    /**
     * A version is the current one of its dataset. One message per dataset and version, whoever says it and however
     * many times.
     */
    public static Publication forecastUpdated(ModelVersion version, UUID runId) {
        TrainedModel model = version.model();
        Accuracy accuracy = model.accuracy();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("modelVersion", version.version());
        payload.put("dataset", version.dataset().name());
        payload.put("weekStart", model.lastWeek().plusWeeks(1).toString());
        payload.put("trainedAt", version.trainedAt().toString());
        payload.put("series", (int) model.series().stream()
                .filter(series -> series.forecast().status() == ForecastStatus.OK).count());
        payload.put("backtestWeeks", model.backtestWeeks());
        payload.put("wape", accuracy == null ? null : Figures.fraction(accuracy.wape()));
        payload.put("mape", accuracy == null ? null : Figures.fraction(accuracy.mape()));
        payload.put("mapeSkippedWeeks", accuracy == null ? 0 : accuracy.mapeSkippedWeeks());
        payload.put("intervalCoverage", accuracy == null ? null : Figures.fraction(accuracy.intervalCoverage()));
        return Publication.of(FORECAST_UPDATED, version.dataset().name(), version.version(), version.trainedAt(),
                runId, payload);
    }

    /**
     * The blood types and components of which more units are expected to be asked for next week than there will be:
     * the forecast demand of that week is higher than the available units that do not expire before it starts. One
     * message per blood type, component, week and dataset, whoever says it and however many times.
     *
     * @param forecast the forecast in force
     * @param units    the available units, with the moment each one expires
     * @param nextWeek the Monday of the week after the one in progress
     * @param now      when this is said
     */
    public static List<Publication> shortages(CurrentForecast forecast, List<AvailableUnits> units, LocalDate nextWeek,
            Instant now, UUID runId) {
        Instant start = nextWeek.atStartOfDay(Period.ZONE).toInstant();
        Dataset dataset = forecast.dataset();
        List<Publication> shortages = new ArrayList<>();
        for (ModelSeries series : forecast.model().series()) {
            long ahead = ChronoUnit.WEEKS.between(series.lastWeek(), nextWeek);
            if (series.forecast().status() != ForecastStatus.OK || ahead < 1
                    || ahead > series.forecast().weeks().size()) {
                continue;
            }
            Interval week = series.forecast().weeks().get((int) ahead - 1);
            double demand = Figures.units(week.demand());
            int available = (int) units.stream()
                    .filter(some -> series.is(some.bloodType(), some.component()))
                    .flatMap(some -> some.expiries().stream())
                    .filter(expiry -> expiry.isAfter(start)).count();
            if (demand > available) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("bloodType", series.bloodType());
                payload.put("component", series.component());
                payload.put("weekStart", nextWeek.toString());
                payload.put("forecastDemand", demand);
                payload.put("low", Figures.units(week.low()));
                payload.put("high", Figures.units(week.high()));
                payload.put("availableUnits", available);
                payload.put("modelVersion", forecast.modelVersion());
                payload.put("dataset", dataset.name());
                payload.put("demo", dataset == Dataset.DEMO);
                shortages.add(Publication.of(SHORTAGE_PREDICTED,
                        dataset + ":" + series.bloodType() + ":" + series.component() + ":" + nextWeek, 1, now, runId,
                        payload));
            }
        }
        return shortages;
    }
}
