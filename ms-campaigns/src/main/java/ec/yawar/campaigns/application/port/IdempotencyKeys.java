package ec.yawar.campaigns.application.port;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** The Idempotency-Key of each create, with what it created. Kept for a day. */
public interface IdempotencyKeys {

    Optional<Entry> find(String key);

    /**
     * @throws ec.yawar.campaigns.application.ConcurrentChangeException the key is being used by another request now
     */
    void save(String key, String fingerprint, UUID campaignId, Instant now);

    /** @param fingerprint what the request asked for, to tell a retry from another request with the same key */
    record Entry(String fingerprint, UUID campaignId) {
    }
}
