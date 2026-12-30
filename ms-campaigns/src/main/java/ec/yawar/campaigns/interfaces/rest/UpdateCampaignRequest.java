package ec.yawar.campaigns.interfaces.rest;

import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * Body of the edit (schema {@code UpdateCampaign}). {@code pointId} null or absent: every point. {@code durationDays}
 * absent: it does not change.
 */
record UpdateCampaignRequest(
        @NotNull BloodType bloodType,
        UUID pointId,
        @NotBlank @Size(max = 40) String templateId,
        @Min(1) @Max(Campaign.MAX_DURATION_DAYS) Integer durationDays) {
}
