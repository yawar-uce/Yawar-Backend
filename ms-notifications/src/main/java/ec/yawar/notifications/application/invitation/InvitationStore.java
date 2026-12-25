package ec.yawar.notifications.application.invitation;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Port to the invitations this service was asked to send. It stores no donor. */
public interface InvitationStore {

    /**
     * Where an invitation came from, to answer in the same conversation.
     *
     * @param commandId     id of the message that asked for it
     * @param correlationId the conversation of that message
     */
    record Origin(UUID commandId, String correlationId) {
    }

    /** @return false when that invitation is already known: it is not handled again */
    boolean add(UUID invitationId, Origin origin, Instant now);

    /** Ends it, once. @return where it came from, or empty when it had ended before or nobody knows it */
    Optional<Origin> end(UUID invitationId, InvitationOutcome outcome, Instant now);
}
