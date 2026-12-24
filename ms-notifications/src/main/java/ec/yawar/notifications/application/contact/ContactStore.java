package ec.yawar.notifications.application.contact;

import ec.yawar.notifications.application.recipient.DonorData;
import ec.yawar.notifications.domain.contact.Contact;
import java.util.UUID;

/** Port to the contact of each donor, encrypted at rest. */
public interface ContactStore extends DonorData {

    /** {@link Contact#none} when nothing is stored. */
    Contact find(UUID donorId);

    /** Writes it with the next version, and returns it. */
    Contact save(Contact contact);
}
