package ec.yawar.analytics.infrastructure.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How the events of the service are published ({@code yawar.analytics.publications}).
 *
 * @param cron           when a round of the relay runs; "-" never
 * @param confirmTimeout how long the broker has to confirm a message
 */
@ConfigurationProperties(prefix = "yawar.analytics.publications")
public record PublicationProperties(@DefaultValue("*/15 * * * * *") String cron,
        @DefaultValue("5s") Duration confirmTimeout) {
}
