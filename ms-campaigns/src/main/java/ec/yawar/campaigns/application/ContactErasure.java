package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.Contacts;
import ec.yawar.campaigns.application.port.Invitations;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Erases what links a donor to a campaign that ended long ago. {@link #KEPT} after a campaign was closed or cancelled
 * its invitations lose the key of their donor, so nothing here says any more who was invited. The invitations
 * themselves stay, and with them the totals; the appointments are followed by a key of their own and keep counting.
 * Safe to repeat and to run in several instances at once: taking a key away twice changes nothing.
 */
@Service
public class ContactErasure {

    /** How long after its end a campaign still knows, by their keys, whom it invited. */
    public static final Duration KEPT = Duration.ofDays(90);
    /** The most campaigns one run looks at; what is left waits for the next run. */
    static final int BATCH = 100;

    /**
     * @param campaigns   campaigns whose contacts were erased in this run
     * @param invitations invitations that lost the key of their donor
     */
    public record Result(int campaigns, int invitations) {
    }

    private final CampaignStore store;
    private final Invitations invitations;
    private final Contacts contacts;
    private final Clock clock;

    ContactErasure(CampaignStore store, Invitations invitations, Contacts contacts, Clock clock) {
        this.store = store;
        this.invitations = invitations;
        this.contacts = contacts;
        this.clock = clock;
    }

    public Result run() {
        Instant now = clock.instant();
        // No donor waits longer than the interval between invitations; the database drops these by itself, and this
        // makes sure of it.
        contacts.dropFree(now);
        int campaigns = 0;
        int erased = 0;
        for (UUID campaignId : store.endedWithContacts(now.minus(KEPT), BATCH)) {
            erased += invitations.forgetCampaign(campaignId);
            // Marked last: a run that stops in between finds the campaign again.
            store.contactsErased(campaignId, now);
            campaigns++;
        }
        return new Result(campaigns, erased);
    }
}
