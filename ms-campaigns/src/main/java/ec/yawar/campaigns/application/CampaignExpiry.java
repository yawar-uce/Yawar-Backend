package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignResults;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.UnitOfWork;
import ec.yawar.platform.outbox.Outbox;
import java.time.Clock;
import org.springframework.stereotype.Service;

/** Closes the ACTIVE campaigns whose last day has passed. */
@Service
public class CampaignExpiry {

    CampaignExpiry(CampaignStore store, Outbox outbox, UnitOfWork work, CampaignResults results, Clock clock) {
    }

    /** @return campaigns closed by this call */
    public int closeExpired() {
        return 0;
    }
}
