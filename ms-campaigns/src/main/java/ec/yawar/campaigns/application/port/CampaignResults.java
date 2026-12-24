package ec.yawar.campaigns.application.port;

import java.util.UUID;

/** What a campaign achieved so far, in totals. Never who. */
public interface CampaignResults {

    Totals totals(UUID campaignId);

    /** @param invited invitations that went out */
    record Totals(int invited, int appointments, int donations) {

        public static Totals none() {
            return new Totals(0, 0, 0);
        }
    }
}
