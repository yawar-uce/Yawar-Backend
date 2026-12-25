package ec.yawar.analytics.application.model;

import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.application.publication.PublicationStore;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainingRun;
import java.time.Clock;
import org.springframework.stereotype.Service;

/** Keeps what a training has to tell the other services. */
@Service
public class Announcer {

    public Announcer(IndicatorsReader reader, PublicationStore publications, ShortageSettings settings, Clock clock) {
        // Nothing yet.
    }

    /** @return how many messages were new */
    public int announce(TrainingRun run, ModelVersion inForce, CurrentForecast forecast) {
        return 0;
    }
}
