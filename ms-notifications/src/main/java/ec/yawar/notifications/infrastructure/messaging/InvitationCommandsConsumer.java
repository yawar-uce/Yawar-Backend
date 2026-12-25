package ec.yawar.notifications.infrastructure.messaging;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import org.springframework.stereotype.Component;

/** Receives the invitations of the campaigns of ms-campaigns: one command for each donor. */
@Component
class InvitationCommandsConsumer extends BaseConsumer {

    static final String QUEUE = "notifications.commands";
    static final String SEND_INVITATION = "notifications.send-invitation";

    InvitationCommandsConsumer(ConsumerSupport support) {
        super(support);
    }

    @Override
    public String queue() {
        return QUEUE;
    }

    @Override
    protected void handle(Envelope envelope) {
        // Nothing yet.
    }
}
