package ec.yawar.campaigns.infrastructure.persistence;

import ec.yawar.campaigns.application.port.CampaignResults;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Until the invitations and their outcomes are stored (YAW-411) every total is zero. */
@Component
class NoResultsYet implements CampaignResults {

    @Override
    public Totals totals(UUID campaignId) {
        return Totals.none();
    }
}
