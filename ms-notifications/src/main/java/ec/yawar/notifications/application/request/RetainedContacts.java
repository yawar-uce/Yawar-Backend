package ec.yawar.notifications.application.request;

import ec.yawar.notifications.application.contact.ContactStore;
import ec.yawar.notifications.application.message.MessageStore;
import ec.yawar.notifications.domain.contact.Contact;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Restricted retention (ADR-056). While it is off nothing is kept, and what was kept before is deleted. */
@Service
public class RetainedContacts {

    private final RetentionPolicy policy;
    private final RetainedContactStore store;
    private final ContactStore contacts;
    private final MessageStore messages;
    private final Clock clock;

    RetainedContacts(RetentionPolicy policy, RetainedContactStore store, ContactStore contacts, MessageStore messages,
            Clock clock) {
        this.policy = policy;
        this.store = store;
        this.contacts = contacts;
        this.messages = messages;
        this.clock = clock;
    }

    /** Just before the data of the donor is erased, and only for who has a recorded donation. */
    @Transactional
    public void accountDeleted(UUID donorId) {
        if (!policy.enabled() || !messages.hasDonated(donorId)) {
            return;
        }
        Contact contact = contacts.find(donorId);
        if (contact.effectiveChannel() != null) {
            store.keep(contact, clock.instant().atZone(ZoneOffset.UTC).plus(policy.period()).toInstant());
        }
    }

    /** Only for a request to contact the blood bank. */
    @Transactional(readOnly = true)
    public Optional<Contact> find(UUID donorId) {
        return policy.enabled() ? store.find(donorId, clock.instant()) : Optional.empty();
    }

    @Transactional
    void used(UUID requestId, UUID donorId, String usedBy) {
        store.used(requestId, donorId, usedBy, clock.instant());
    }

    @Transactional
    public void purge() {
        Instant now = clock.instant();
        if (policy.enabled()) {
            store.deleteExpired(now);
        } else {
            store.deleteAll();
        }
    }
}
