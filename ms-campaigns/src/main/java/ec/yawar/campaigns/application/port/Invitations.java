package ec.yawar.campaigns.application.port;

import ec.yawar.campaigns.domain.InvitationState;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The invitations of the campaigns and the pages of a launch that were already handled. */
public interface Invitations {

    /**
     * One invitation, PENDING when it is born. It names the donor by key, never by id.
     *
     * @param id when it is added, the id that travels to ms-notifications, kept only until the outcome arrives; when it
     *           is read back, the private id it is stored under, which appointments refer to
     */
    record Invitation(UUID id, UUID campaignId, String donorKey, Instant createdAt) {
    }

    /** One page of the answer to a launch. */
    record Page(UUID launchId, UUID campaignId, int number, int pages) {
    }

    /** What is known of a launch: how many of its pages were handled and how many donors they left. */
    record Progress(int pagesSeen, int pages, int recipients) {

        public boolean complete() {
            return pages > 0 && pagesSeen >= pages;
        }
    }

    /**
     * An invitation that just ended.
     *
     * @param donorKey null when the donor was forgotten meanwhile
     * @param launchId the launch that reserved the donor; null when nothing is known of it any more
     */
    record Ended(UUID campaignId, String donorKey, UUID launchId) {
    }

    boolean seen(UUID launchId, int page);

    /** Stores the invitations of a page and marks the page as handled; the same page twice is a duplicate key. */
    void add(Page page, List<Invitation> invitations);

    Progress progress(UUID launchId);

    /**
     * Ends an invitation that is PENDING, or that was CANCELLED when its command had already left. One that ended
     * before stays as it is.
     *
     * @param invitationId the id that travels, which is forgotten here
     * @return the invitation, when this call ended it
     */
    Optional<Ended> end(UUID invitationId, InvitationState outcome);

    /**
     * Forgets the id that travels of every invitation created at that instant or before, whatever became of it. An
     * outcome that arrives later finds nothing: the invitation stays as it was.
     *
     * @return how many still had one
     */
    int forgetIds(Instant createdNotAfter);

    /**
     * Takes the key of the donor out of every invitation of a campaign: they still count, and belong to nobody.
     *
     * @return how many had one
     */
    int forgetCampaign(UUID campaignId);

    /** The campaign of the latest invitation that names that donor; empty when none does. */
    Optional<UUID> latestCampaign(String donorKey);

    /** The last invitation that donor had at that instant, whatever became of it. */
    Optional<Invitation> latest(String donorKey, Instant notAfter);

    /** Takes the key of a donor out of every invitation: they still count, and belong to nobody. */
    void forgetDonor(String donorKey);
}
