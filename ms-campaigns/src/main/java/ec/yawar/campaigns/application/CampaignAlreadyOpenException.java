package ec.yawar.campaigns.application;

import ec.yawar.campaigns.domain.BloodType;
import java.util.UUID;

/** Another campaign for that blood type and point is DRAFT, READY or ACTIVE. */
public class CampaignAlreadyOpenException extends RuntimeException {

    private final BloodType bloodType;
    private final UUID pointId;
    private final UUID openCampaignId;

    public CampaignAlreadyOpenException(BloodType bloodType, UUID pointId) {
        this(bloodType, pointId, null);
    }

    public CampaignAlreadyOpenException(BloodType bloodType, UUID pointId, UUID openCampaignId) {
        super("a campaign for that blood type and point is already open");
        this.bloodType = bloodType;
        this.pointId = pointId;
        this.openCampaignId = openCampaignId;
    }

    public BloodType bloodType() {
        return bloodType;
    }

    /** Null means every point. */
    public UUID pointId() {
        return pointId;
    }

    /** The open campaign, when it is known. */
    public UUID openCampaignId() {
        return openCampaignId;
    }
}
