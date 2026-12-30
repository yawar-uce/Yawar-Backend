package ec.yawar.notifications.application.contact;

import ec.yawar.notifications.application.recipient.DonorData;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Port to the one-time codes that stop the invitations of campaigns. Only their hash is stored. */
public interface StopCodeStore extends DonorData {

    void add(String codeHash, UUID donorId, Instant expiresAt);

    /** Uses the code, once: the donor it belongs to, or empty when it is used, expired or unknown. */
    Optional<UUID> use(String codeHash, Instant now);

    /** Removes the codes that expired. */
    void purge(Instant now);
}
