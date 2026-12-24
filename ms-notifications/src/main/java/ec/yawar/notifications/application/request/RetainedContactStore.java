package ec.yawar.notifications.application.request;

import ec.yawar.notifications.domain.contact.Contact;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Port to the contacts that outlive an account, apart from the others and encrypted with another key. */
public interface RetainedContactStore {

    void keep(Contact contact, Instant expiresAt);

    /** Empty also when its time ended and nobody deleted it yet. */
    Optional<Contact> find(UUID donorId, Instant now);

    void used(UUID requestId, UUID donorId, String usedBy, Instant now);

    void deleteExpired(Instant now);

    void deleteAll();
}
