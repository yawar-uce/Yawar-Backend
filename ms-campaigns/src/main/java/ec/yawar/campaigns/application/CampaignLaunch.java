package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.platform.outbox.Outbox;
import java.time.Instant;
import java.util.UUID;

/** The launch, the same whether a person or the service starts it. Runs inside the transaction of the caller. */
final class CampaignLaunch {

    private CampaignLaunch() {
    }

    /**
     * Makes a READY campaign ACTIVE, publishes it and asks ms-donors who to invite: between the count and the launch a
     * donor may have withdrawn the permission.
     *
     * @throws ec.yawar.campaigns.domain.InvalidCampaignTransitionException it is not READY
     * @throws ec.yawar.campaigns.domain.CampaignWithoutRecipientsException its number is zero
     */
    static Campaign start(Campaign ready, Instant now, CampaignStore store, Outbox outbox) {
        CampaignTemplate template = CampaignTemplates.find(ready.templateId())
                .orElseThrow(UnknownTemplateException::new);
        Campaign active = ready.launch(template, UUID.randomUUID(), now);
        store.update(active);
        outbox.append(CampaignMessages.launched(active));
        outbox.append(CampaignMessages.whoToInvite(active));
        return active;
    }
}
