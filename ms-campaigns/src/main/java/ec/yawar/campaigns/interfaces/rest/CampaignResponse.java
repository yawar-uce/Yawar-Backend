package ec.yawar.campaigns.interfaces.rest;

import ec.yawar.campaigns.domain.Audience;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.campaigns.domain.CloseReason;
import ec.yawar.campaigns.domain.Total;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** One campaign as the contract describes it (schema {@code Campaign}). Never who would be invited: only how many. */
record CampaignResponse(UUID id, CampaignStatus status, CampaignOrigin origin, boolean demo, BloodType bloodType,
                        UUID pointId, String templateId, int templateVersion, int durationDays, LocalDate forecastWeek,
                        AudienceResponse audience, Instant createdAt, Instant launchedAt, Instant closesAt,
                        Instant closedAt, CloseReason closeReason, Instant cancelledAt, long version) {

    /**
     * Schema {@code Audience}. The question in flight stays inside the service.
     *
     * @param masked true when the number is between 1 and 4 and this caller does not get it
     */
    record AudienceResponse(Audience.Status status, Integer total, boolean masked, Instant countedAt) {

        static AudienceResponse of(Audience audience, boolean exact) {
            Integer total = audience.total();
            Total shown = total == null || exact ? new Total(total, false) : Total.safe(total);
            return new AudienceResponse(audience.status(), shown.value(), shown.masked(), audience.countedAt());
        }
    }

    /** @param exact false for who must not learn a number between 1 and 4 */
    static CampaignResponse of(Campaign campaign, boolean exact) {
        return new CampaignResponse(campaign.id(), campaign.status(), campaign.origin(), campaign.demo(),
                campaign.bloodType(), campaign.pointId(), campaign.templateId(), campaign.templateVersion(),
                campaign.durationDays(), campaign.forecastWeek(), AudienceResponse.of(campaign.audience(), exact),
                campaign.createdAt(), campaign.launchedAt(), campaign.closesAt(), campaign.closedAt(),
                campaign.closeReason(), campaign.cancelledAt(), campaign.version());
    }
}
