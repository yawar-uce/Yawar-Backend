package ec.yawar.platform.inbox;

import java.util.UUID;

/**
 * Where a consumer remembers the events it already handled (idempotent consumer, YAW-DOC-07 §9.2). {@link InboxStore}
 * keeps them in PostgreSQL; a service on another database brings its own implementation.
 */
public interface IdempotentInbox {

    /**
     * Records the event for this consumer inside the current transaction.
     *
     * @return {@code true} the first time, {@code false} for a duplicate delivery
     */
    boolean markReceived(UUID eventId, String consumer, String eventType);
}
