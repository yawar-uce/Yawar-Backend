package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.Appointments;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.Contacts;
import ec.yawar.campaigns.application.port.Invitations;
import ec.yawar.campaigns.application.port.UnitOfWork;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Erases what links a donor to a campaign that ended long ago. {@link #KEPT} after a campaign was closed or cancelled
 * its invitations lose the key of their donor and its appointments become anonymous tallies, so nothing here says any
 * more who was invited. The invitations and the tallies stay, and with them the totals, frozen from then on. Safe to
 * repeat and to run in several instances at once: what was taken away once is not there to take again.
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
    private final Appointments appointments;
    private final UnitOfWork work;
    private final Clock clock;

    ContactErasure(CampaignStore store, Invitations invitations, Contacts contacts, Appointments appointments,
                   UnitOfWork work, Clock clock) {
        this.store = store;
        this.invitations = invitations;
        this.contacts = contacts;
        this.appointments = appointments;
        this.work = work;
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
            erased += work.run(() -> {
                appointments.forgetCampaign(campaignId);
                return invitations.forgetCampaign(campaignId);
            });
            // Marked last: a run that stops in between finds the campaign again.
            store.contactsErased(campaignId, now);
            campaigns++;
        }
        return new Result(campaigns, erased);
    }
}
