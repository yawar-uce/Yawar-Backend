package ec.yawar.campaigns.infrastructure.scheduling;

import ec.yawar.campaigns.application.CampaignExpiry;
import org.springframework.stereotype.Component;

/** Runs the expiry of the campaigns on a schedule. */
@Component
public class CampaignExpiryJob {

    CampaignExpiryJob(CampaignExpiry expiry) {
    }

    void run() {
    }
}
