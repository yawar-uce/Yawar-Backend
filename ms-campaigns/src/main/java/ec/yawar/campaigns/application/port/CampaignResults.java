package ec.yawar.campaigns.application.port;

import java.util.UUID;

/** What a campaign achieved so far, in totals. Never who. */
public interface CampaignResults {

    Totals totals(UUID campaignId);

    /**
     * {@code recipients} = {@code pending} + {@code invited} + {@code notSent}.
     *
     * @param recipients   donors found at the launch who had no invitation in the interval before
     * @param pending      invitations whose end is not known yet
     * @param invited      invitations that went out
     * @param notSent      invitations that did not go out, whatever the reason
     * @param appointments invited donors with an appointment booked between their invitation and the end
     * @param donations    donations of those appointments
     */
    record Totals(int recipients, int pending, int invited, int notSent, int appointments, int donations) {

        public static Totals none() {
            return new Totals(0, 0, 0, 0, 0, 0);
        }
    }
}
