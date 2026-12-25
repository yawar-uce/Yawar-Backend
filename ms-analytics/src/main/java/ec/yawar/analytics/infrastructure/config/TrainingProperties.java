package ec.yawar.analytics.infrastructure.config;

import ec.yawar.analytics.domain.indicators.Dataset;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The trainings ({@code yawar.analytics.training}).
 *
 * @param cron           when the training of the week is asked for (America/Guayaquil); {@code -} never. Every day by
 *                       default: the run of a week is one, so only the first time of the week trains, and a day on
 *                       which the service was down is made up for the next
 * @param datasets       the datasets trained every week
 * @param confirmTimeout how long the broker has to confirm that it took a training
 */
@ConfigurationProperties("yawar.analytics.training")
public record TrainingProperties(@DefaultValue("0 0 6 * * *") String cron, @DefaultValue("REAL") List<Dataset> datasets,
        @DefaultValue("5s") Duration confirmTimeout) {
}
