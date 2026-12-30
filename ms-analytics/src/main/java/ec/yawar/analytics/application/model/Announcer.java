package ec.yawar.analytics.application.model;

import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.application.publication.PublicationStore;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.model.Announcements;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainingRun;
import ec.yawar.analytics.domain.publication.Publication;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Keeps what a training has to tell the other services: which version is the current one, and the shortages expected
 * next week. It only keeps it; the relay publishes it. Everything has an id computed from what it says, so keeping it
 * again, in a repeated run or in another training of the same week, keeps nothing new.
 */
@Service
public class Announcer {

    private final IndicatorsReader reader;
    private final PublicationStore publications;
    private final ShortageSettings settings;
    private final Clock clock;

    public Announcer(IndicatorsReader reader, PublicationStore publications, ShortageSettings settings, Clock clock) {
        this.reader = reader;
        this.publications = publications;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * @param inForce  the current version of the dataset of the run
     * @param forecast what that version says today
     * @return how many messages were new
     * @throws ec.yawar.analytics.application.indicators.AnalyticsUnavailableException the database cannot answer now
     */
    public int announce(TrainingRun run, ModelVersion inForce, CurrentForecast forecast) {
        List<Publication> messages = new ArrayList<>();
        messages.add(Announcements.forecastUpdated(inForce, run.id()));
        Dataset dataset = forecast.dataset();
        // A shortage of fictitious demand is nobody's shortage: it is said only when somebody asked for it.
        if (dataset == Dataset.REAL || settings.publishDemoShortages()) {
            LocalDate nextWeek = Period.weekOf(Period.today(clock)).plusWeeks(1);
            Instant start = nextWeek.atStartOfDay(Period.ZONE).toInstant();
            messages.addAll(Announcements.shortages(forecast, reader.availableUnits(dataset, start), nextWeek,
                    clock.instant(), run.id()));
        }
        int kept = 0;
        for (Publication message : messages) {
            kept += publications.add(message) ? 1 : 0;
        }
        return kept;
    }
}
