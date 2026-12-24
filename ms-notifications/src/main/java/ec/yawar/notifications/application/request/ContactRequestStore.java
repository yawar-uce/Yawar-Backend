package ec.yawar.notifications.application.request;

import ec.yawar.notifications.application.Page;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Port to the requests, with the status that their deliveries give them. */
public interface ContactRequestStore {

    Optional<ContactRequest> find(String requestedBy, String key);

    /** @return false when that person already used the key; it waits for a request that is being stored with it */
    boolean add(UUID id, UUID donorId, String requestedBy, String key, Instant now);

    /** The newest first. */
    Page<ContactRequest> page(UUID donorId, int page, int size);
}
