package ec.yawar.notifications.application.invitation;

import ec.yawar.notifications.application.contact.OptOutStore;
import ec.yawar.notifications.application.invitation.InvitationStore.Origin;
import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.domain.message.Texts;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes the invitations of the campaigns. This service is asked to invite a donor and nothing else: it never learns the
 * campaign, and what it answers never names the donor.
 */
@Service
public class Invitations {

    /** @param subject and {@code body}: the fixed text of a template of ms-campaigns */
    public record Invitation(UUID id, UUID donorId, String subject, String body) {
    }

    private final InvitationStore store;
    private final InvitationOutcomes outcomes;
    private final RecipientStore recipients;
    private final OptOutStore optOuts;
    private final Messages messages;
    private final Clock clock;

    Invitations(InvitationStore store, InvitationOutcomes outcomes, RecipientStore recipients, OptOutStore optOuts,
            Messages messages, Clock clock) {
        this.store = store;
        this.outcomes = outcomes;
        this.recipients = recipients;
        this.optOuts = optOuts;
        this.messages = messages;
        this.clock = clock;
    }

    /**
     * Writes it in the inbox and leaves it for the sender, or answers at once why not. A donor nobody knows is not
     * stored for this: an id that came in a command is not a donor yet.
     */
    @Transactional
    public void receive(Invitation invitation, Origin origin) {
        if (!store.add(invitation.id(), origin, clock.instant())) {
            return;
        }
        String source = InvitationOutcomes.sourceOf(invitation.id());
        if (!recipients.find(invitation.donorId()).communications() || !consents(recipients.lock(invitation.donorId()))) {
            outcomes.end(source, InvitationOutcome.SKIPPED_CONSENT);
        } else if (optOuts.optedOut(invitation.donorId())) {
            outcomes.end(source, InvitationOutcome.SKIPPED_OPT_OUT);
        } else if (!messages.toDonor(source, invitation.donorId(), Texts.invitation(invitation.subject(),
                invitation.body()))) {
            outcomes.end(source, InvitationOutcome.FAILED);
        }
    }

    private static boolean consents(Recipient donor) {
        return !donor.erased() && donor.communications();
    }
}
