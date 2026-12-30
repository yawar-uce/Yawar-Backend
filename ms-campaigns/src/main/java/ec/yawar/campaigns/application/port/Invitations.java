package ec.yawar.campaigns.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The invitations of the campaigns and the pages of a launch that were already handled. */
public interface Invitations {

    /** One invitation, PENDING when it is born. It names the donor by key, never by id. */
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

    boolean seen(UUID launchId, int page);

    /** Stores the invitations of a page and marks the page as handled; the same page twice is a duplicate key. */
    void add(Page page, List<Invitation> invitations);

    Progress progress(UUID launchId);

    /** Takes the key of a donor out of every invitation: they still count, and belong to nobody. */
    void forgetDonor(String donorKey);
}
