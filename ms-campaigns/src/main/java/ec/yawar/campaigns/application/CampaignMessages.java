package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignResults;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.Total;
import ec.yawar.platform.outbox.OutboxMessage;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** The messages of this service, as docs/asyncapi/ms-campaigns.yaml describes them. No message holds a person. */
final class CampaignMessages {

    static final String RESOLVE_AUDIENCE = "donors.resolve-audience";
    static final String CAMPAIGN_LAUNCHED = "campaigns.campaign.launched";
    static final String CAMPAIGN_CLOSED = "campaigns.campaign.closed";
    static final String SEND_INVITATION = "notifications.send-invitation";

    private CampaignMessages() {
    }

    /**
     * The question "how many donors could this campaign invite". It names the question ({@code audienceId}) and never
     * the campaign: only this service knows which campaign a question belongs to.
     */
    static OutboxMessage count(Campaign campaign) {
        return resolveAudience(campaign, "COUNT");
    }

    /** The question "who can this campaign invite", asked at the launch: the answer brings the ids, in pages. */
    static OutboxMessage whoToInvite(Campaign campaign) {
        return resolveAudience(campaign, "LAUNCH");
    }

    static OutboxMessage launched(Campaign campaign) {
        Map<String, Object> payload = identity(campaign);
        payload.put("templateId", campaign.templateId());
        payload.put("templateVersion", campaign.templateVersion());
        payload.put("launchedAt", campaign.launchedAt().toString());
        payload.put("closesAt", campaign.closesAt().toString());
        return OutboxMessage.event(CAMPAIGN_LAUNCHED, "campaign", campaign.id().toString(), campaign.version(),
                payload);
    }

    static OutboxMessage closed(Campaign campaign, CampaignResults.Totals totals) {
        Map<String, Object> payload = identity(campaign);
        payload.put("launchedAt", campaign.launchedAt().toString());
        payload.put("closedAt", campaign.closedAt().toString());
        payload.put("closeReason", campaign.closeReason().name());
        Map<String, Object> published = new LinkedHashMap<>();
        // The event leaves this service: nobody who reads it learns a number between 1 and 4.
        published.put("invited", total(Total.safe(totals.invited())));
        published.put("appointments", total(Total.safe(totals.appointments())));
        published.put("donations", total(Total.safe(totals.donations())));
        payload.put("totals", published);
        return OutboxMessage.event(CAMPAIGN_CLOSED, "campaign", campaign.id().toString(), campaign.version(), payload);
    }

    /**
     * One invitation for one donor. It names the invitation and the donor, and nothing of the campaign: no id of it,
     * no blood type, no point. The text is the fixed one of the template.
     */
    static OutboxMessage invitation(UUID invitationId, UUID donorId, CampaignTemplate template) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("invitationId", invitationId.toString());
        payload.put("donorId", donorId.toString());
        payload.put("subject", template.subject());
        payload.put("body", template.body());
        return OutboxMessage.command(SEND_INVITATION, "invitation", invitationId.toString(), 1, payload);
    }

    private static Map<String, Object> identity(Campaign campaign) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("campaignId", campaign.id().toString());
        payload.put("origin", campaign.origin().name());
        payload.put("demo", campaign.demo());
        payload.put("bloodType", campaign.bloodType().name());
        payload.put("pointId", campaign.pointId() == null ? null : campaign.pointId().toString());
        return payload;
    }

    private static Map<String, Object> total(Total shown) {
        Map<String, Object> total = new LinkedHashMap<>();
        total.put("value", shown.value());
        total.put("masked", shown.masked());
        return total;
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
