package ec.yawar.notifications.infrastructure.messaging;

import ec.yawar.notifications.application.invitation.InvitationEvents;
import ec.yawar.notifications.application.invitation.InvitationOutcome;
import ec.yawar.notifications.application.invitation.InvitationStore.Origin;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import ec.yawar.platform.tracing.Correlation;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * Answers ms-campaigns through the outbox with the command {@code campaigns.invitation-outcome}. The answer goes on the
 * conversation of the invitation and of nothing else: the sender that knows the end is handling other messages too.
 */
@Component
class OutboxInvitationEvents implements InvitationEvents {

    static final String OUTCOME = "campaigns.invitation-outcome";

    private final Outbox outbox;

    OutboxInvitationEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    record Ended(UUID invitationId, InvitationOutcome outcome) {
    }

    @Override
    public void ended(UUID invitationId, InvitationOutcome outcome, Origin origin) {
        String mine = MDC.get(Correlation.MDC_CORRELATION_ID);
        MDC.put(Correlation.MDC_CORRELATION_ID, origin.correlationId());
        try {
            // An invitation ends once, so its version is always 1.
            outbox.append(OutboxMessage.command(OUTCOME, "invitation", invitationId.toString(), 1,
                    new Ended(invitationId, outcome)).withCausationId(origin.commandId().toString()));
        } finally {
            if (mine == null) {
                MDC.remove(Correlation.MDC_CORRELATION_ID);
            } else {
                MDC.put(Correlation.MDC_CORRELATION_ID, mine);
            }
        }
    }
}
