package ec.yawar.analytics.infrastructure.scheduling;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.model.TrainingRequests;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.infrastructure.config.TrainingProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Asks for the training of the week. Every replica asks, and every day: the run of a dataset and a week is one,
 * whoever asks and however many times, so the first request of the week trains and the others find it done.
 */
@Component
public class WeeklyTraining {

    private static final Logger log = LoggerFactory.getLogger(WeeklyTraining.class);

    private final TrainingRequests requests;
    private final TrainingProperties properties;

    public WeeklyTraining(TrainingRequests requests, TrainingProperties properties) {
        this.requests = requests;
        this.properties = properties;
    }

    @Scheduled(cron = "${yawar.analytics.training.cron:0 0 6 * * *}", zone = "America/Guayaquil")
    public void ask() {
        for (Dataset dataset : properties.datasets()) {
            try {
                requests.weekly(dataset);
            } catch (AnalyticsUnavailableException e) {
                log.warn("The weekly training of {} could not be asked for now; the next time will", dataset);
            }
        }
    }
}
