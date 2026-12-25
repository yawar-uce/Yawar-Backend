package ec.yawar.campaigns.infrastructure.scheduling;

import ec.yawar.campaigns.application.CampaignExpiry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the expiry of the campaigns every {@code yawar.campaigns.expiry-cron} (5 minutes; {@code -} turns it off). A
 * run that fails is logged and the next one tries again. Every replica may run it: the expiry closes each campaign
 * once.
 */
@Component
public class CampaignExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(CampaignExpiryJob.class);

    private final CampaignExpiry expiry;

    CampaignExpiryJob(CampaignExpiry expiry) {
        this.expiry = expiry;
    }

    @Scheduled(cron = "${yawar.campaigns.expiry-cron:0 */5 * * * *}")
    void run() {
        try {
            int closed = expiry.closeExpired();
            if (closed > 0) {
                log.info("Closed {} expired campaign(s)", closed);
            }
        } catch (RuntimeException e) {
            // The type is enough, and the next tick tries again.
            log.error("The expiry of the campaigns failed ({}); it will run again on the next tick",
                    e.getClass().getSimpleName());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Schedule {
    }
}
