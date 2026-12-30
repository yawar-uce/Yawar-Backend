package ec.yawar.campaigns.domain;

/** The status of the campaign does not allow the change that was asked for. */
public class InvalidCampaignTransitionException extends RuntimeException {

    private final CampaignStatus from;
    private final CampaignStatus to;

    public InvalidCampaignTransitionException(CampaignStatus from, CampaignStatus to) {
        super("a campaign cannot go from " + from + " to " + to);
        this.from = from;
        this.to = to;
    }

    public CampaignStatus from() {
        return from;
    }

    public CampaignStatus to() {
        return to;
    }
}
