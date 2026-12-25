package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.indicators.AvailableUnits;
import ec.yawar.analytics.domain.publication.Publication;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What a training tells the other services, as docs/asyncapi/ms-analytics.yaml describes it. */
public final class Announcements {

    public static final String FORECAST_UPDATED = "analytics.forecast.updated";
    public static final String SHORTAGE_PREDICTED = "analytics.shortage.predicted";

    private Announcements() {
    }

    public static Publication forecastUpdated(ModelVersion version, UUID runId) {
        return new Publication(new UUID(0, 0), "", "", 0, Instant.EPOCH, "", Map.of());
    }

    public static List<Publication> shortages(CurrentForecast forecast, List<AvailableUnits> units, LocalDate nextWeek,
            Instant now, UUID runId) {
        return List.of();
    }
}
