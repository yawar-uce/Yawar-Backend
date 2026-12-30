package ec.yawar.campaigns.application.port;

import ec.yawar.campaigns.domain.AppointmentTrack;
import java.util.Optional;
import java.util.UUID;

/**
 * The appointments of invited donors that this service follows. It names them, and their donor, by keyed hashes only,
 * and once a donor is forgotten or a campaign is old all that is left of them is an anonymous tally of what counts.
 */
public interface Appointments {

    /** The invitation, and so the campaign, an appointment counts for. */
    record Attribution(UUID invitationId, UUID campaignId) {
    }

    /**
     * @param attribution       null while it counts for no campaign
     * @param donorKey          what the appointments of a donor are found by when the donor is forgotten
     * @param relatedCampaignId while it counts for no campaign, the campaign of the latest invitation of the donor:
     *                          only what it is found by when that campaign is old; null otherwise
     */
    record Followed(AppointmentTrack track, Attribution attribution, String donorKey, UUID relatedCampaignId) {
    }

    Optional<Followed> find(String key);

    void save(Followed appointment);

    /**
     * Replaces every appointment of that donor that counts for a campaign by an anonymous tally, and deletes the others.
     * The totals do not change; later events of those appointments find nothing. Safe to repeat.
     */
    void forgetDonor(String donorKey);

    /**
     * The same for every appointment that counts for that campaign, or is followed for nothing under it. Runs in the
     * transaction of the caller.
     */
    void forgetCampaign(UUID campaignId);
}
