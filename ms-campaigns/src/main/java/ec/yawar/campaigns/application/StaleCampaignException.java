package ec.yawar.campaigns.application;

import java.util.UUID;

/** The campaign changed since it was read: the version that was sent is no longer the current one. */
public class StaleCampaignException extends RuntimeException {

    public StaleCampaignException(UUID campaignId) {
        super("campaign " + campaignId + " changed since it was read");
    }
}
