package ec.yawar.notifications.application.contact;

import ec.yawar.notifications.application.recipient.DonorData;
import java.time.Instant;
import java.util.UUID;

/** Port to the donors who asked for no more invitations of campaigns. */
public interface OptOutStore extends DonorData {

    boolean optedOut(UUID donorId);

    /** @return whether it changed something */
    boolean optOut(UUID donorId, Instant now);

    /** @return whether it changed something */
    boolean optIn(UUID donorId);
}
