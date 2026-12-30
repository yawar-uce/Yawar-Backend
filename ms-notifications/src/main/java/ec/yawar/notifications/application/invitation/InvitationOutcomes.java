package ec.yawar.notifications.application.invitation;

import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tells ms-campaigns how each invitation ended, once: whatever comes after the first end changes nothing. An invitation
 * is known in the inbox and in the deliveries by its source.
 */
@Service
public class InvitationOutcomes {

    private static final String SOURCE = "invitation:";

    private final InvitationStore store;
    private final InvitationEvents events;
    private final Clock clock;

    InvitationOutcomes(InvitationStore store, InvitationEvents events, Clock clock) {
        this.store = store;
        this.events = events;
        this.clock = clock;
    }

    /** The source of the message and of the deliveries of an invitation. */
    public static String sourceOf(UUID invitationId) {
        return SOURCE + invitationId;
    }

    /** In the transaction that knows the end, so the answer leaves with it or not at all. */
    @Transactional
    public void end(String source, InvitationOutcome outcome) {
        UUID invitation = UUID.fromString(source.substring(SOURCE.length()));
        store.end(invitation, outcome, clock.instant()).ifPresent(origin -> events.ended(invitation, outcome, origin));
    }
}
