package ec.yawar.analytics.infrastructure.scheduling;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.publication.PublicationRelay;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the relay every few seconds, in every replica: what a training could not publish at once, or what a replica
 * that stopped left half done, goes out in the next round.
 */
@Component
public class PublicationSchedule {

    private static final Logger log = LoggerFactory.getLogger(PublicationSchedule.class);

    private final PublicationRelay relay;

    public PublicationSchedule(PublicationRelay relay) {
        this.relay = relay;
    }

    @Scheduled(cron = "${yawar.analytics.publications.cron:*/15 * * * * *}")
    public void round() {
        try {
            relay.relay();
        } catch (AnalyticsUnavailableException e) {
            log.warn("The relay could not read or mark what it publishes now; the next round will");
        }
    }
}
