package ec.yawar.notifications.application.recipient;

import ec.yawar.notifications.domain.recipient.Recipient;
import java.util.UUID;

/** Port to the stored donors. */
public interface RecipientStore {

    /** The donor, locked until the transaction ends; one that is not stored yet is created unknown. */
    Recipient lock(UUID donorId);

    /** Writes it. A user that belonged to another donor leaves that one. */
    void save(Recipient recipient);
}
