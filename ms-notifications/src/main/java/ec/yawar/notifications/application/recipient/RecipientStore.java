package ec.yawar.notifications.application.recipient;

import ec.yawar.notifications.domain.recipient.Recipient;
import java.util.Optional;
import java.util.UUID;

/** Port to the stored donors. */
public interface RecipientStore {

    /** The donor, locked until the transaction ends; one that is not stored yet is created unknown. */
    Recipient lock(UUID donorId);

    /** Without a lock; {@link Recipient#unknown} when nothing is stored. */
    Recipient find(UUID donorId);

    /** The donor of a token. */
    Optional<Recipient> findByUser(String userId);

    /** The same, locked until the transaction ends: every change of the contact of a donor waits here. */
    Optional<Recipient> lockByUser(String userId);

    /** Writes it. A user that belonged to another donor leaves that one. */
    void save(Recipient recipient);
}
