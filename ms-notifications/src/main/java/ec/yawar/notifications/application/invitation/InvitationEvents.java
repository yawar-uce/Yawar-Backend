package ec.yawar.notifications.application.invitation;

import ec.yawar.notifications.application.invitation.InvitationStore.Origin;
import java.util.UUID;

/** Port to answer ms-campaigns: the invitation and how it ended, never the donor. */
public interface InvitationEvents {

    void ended(UUID invitationId, InvitationOutcome outcome, Origin origin);
}
