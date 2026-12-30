package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.Contacts;
import ec.yawar.campaigns.application.port.Invitations;
import ec.yawar.campaigns.application.port.Invitations.Ended;
import ec.yawar.campaigns.domain.InvitationState;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * How an invitation ended, as ms-notifications tells it. Only one that went out counts as invited and keeps the donor
 * away from other campaigns, for the interval and from the moment it went out; any other end frees the donor at once.
 * An invitation ends once, and what happened to it wins over a cancellation that came too late to stop it.
 */
@Service
public class InvitationOutcomes {

    private final Invitations invitations;
    private final Contacts contacts;
    private final InvitationSettings settings;

    InvitationOutcomes(Invitations invitations, Contacts contacts, InvitationSettings settings) {
        this.invitations = invitations;
        this.contacts = contacts;
        this.settings = settings;
    }

    /**
     * Runs inside the transaction of the consumer.
     *
     * @param at when it ended; it counts the wait of the donor and is not kept with the invitation
     * @return false when nothing changed: the invitation had ended already, or nobody knows it
     */
    public boolean ended(UUID invitationId, InvitationState outcome, Instant at) {
        Optional<Ended> ended = invitations.end(invitationId, outcome);
        // A donor who was forgotten meanwhile has no key left: the invitation counts, and belongs to nobody.
        ended.filter(invitation -> invitation.donorKey() != null && invitation.launchId() != null)
                .ifPresent(invitation -> {
                    if (outcome == InvitationState.SENT) {
                        contacts.invited(invitation.donorKey(), invitation.launchId(), at, at.plus(settings.interval()));
                    } else {
                        contacts.release(invitation.donorKey(), invitation.launchId());
                    }
                });
        return ended.isPresent();
    }
}
