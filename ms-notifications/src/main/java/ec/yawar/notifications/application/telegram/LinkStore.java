package ec.yawar.notifications.application.telegram;

import ec.yawar.notifications.application.recipient.DonorData;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Port to the one-time codes. Only their hash is stored. */
public interface LinkStore extends DonorData {

    /** When the links of a donor were created, from that moment on, the oldest first. */
    List<Instant> createdSince(UUID donorId, Instant since);

    /** Closes the pending code of the donor, if there is one. */
    void close(UUID donorId, Instant now);

    void add(String codeHash, UUID donorId, Instant now, Instant expiresAt);

    /** Uses the code, once: the donor it belongs to, or empty when it is used, closed, expired or unknown. */
    Optional<UUID> use(String codeHash, Instant now);
}
