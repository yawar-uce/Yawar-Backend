package ec.yawar.notifications.infrastructure.messaging;

import ec.yawar.notifications.application.invitation.InvitationStore.Origin;
import ec.yawar.notifications.application.invitation.Invitations;
import ec.yawar.notifications.application.invitation.Invitations.Invitation;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.tracing.Correlation;
import org.springframework.stereotype.Component;

/** Receives the invitations of the campaigns of ms-campaigns: one command for each donor. */
@Component
class InvitationCommandsConsumer extends BaseConsumer {

    static final String QUEUE = "notifications.commands";
    static final String SEND_INVITATION = "notifications.send-invitation";
    /** The limits of the contract: a longer text is not one of the templates. */
    private static final int SUBJECT_LENGTH = 120;
    private static final int BODY_LENGTH = 1000;

    private final Invitations invitations;

    InvitationCommandsConsumer(ConsumerSupport support, Invitations invitations) {
        super(support);
        this.invitations = invitations;
    }

    @Override
    public String queue() {
        return QUEUE;
    }

    @Override
    protected void handle(Envelope envelope) {
        Payload payload = Payload.of(envelope);
        if (!SEND_INVITATION.equals(envelope.eventType())) {
            throw payload.invalid("eventType");
        }
        Invitation invitation = new Invitation(payload.id("invitationId"), payload.id("donorId"),
                text(payload, "subject", SUBJECT_LENGTH), text(payload, "body", BODY_LENGTH));
        String conversation = Correlation.sanitize(envelope.correlationId());
        invitations.receive(invitation, new Origin(envelope.eventId(),
                conversation == null ? envelope.eventId().toString() : conversation));
    }

    private static String text(Payload payload, String name, int longest) {
        String text = payload.text(name);
        if (text.length() > longest) {
            throw payload.invalid(name);
        }
        return text;
    }
}
