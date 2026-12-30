package ec.yawar.campaigns.application;

import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.platform.outbox.OutboxMessage;
import java.util.LinkedHashMap;
import java.util.Map;

/** The messages of this service, as docs/asyncapi/ms-campaigns.yaml describes them. No message holds a person. */
final class CampaignMessages {

    static final String RESOLVE_AUDIENCE = "donors.resolve-audience";

    private CampaignMessages() {
    }

    /**
     * The question "how many donors could this campaign invite". It names the question ({@code audienceId}) and never
     * the campaign: only this service knows which campaign a question belongs to.
     */
    static OutboxMessage count(Campaign campaign) {
        return resolveAudience(campaign, "COUNT");
    }

    private static OutboxMessage resolveAudience(Campaign campaign, String mode) {
        String audienceId = campaign.audience().requestId().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("audienceId", audienceId);
        payload.put("mode", mode);
        payload.put("bloodType", campaign.bloodType().name());
        payload.put("pointId", campaign.pointId() == null ? null : campaign.pointId().toString());
        return OutboxMessage.command(RESOLVE_AUDIENCE, "audience", audienceId, 1, payload);
    }
}
