package ec.yawar.notifications.application.contact;

import ec.yawar.notifications.domain.contact.Contact;
import ec.yawar.notifications.domain.recipient.Recipient;

/** Everything that is stored about a donor, except the messages. */
public record Settings(Recipient recipient, Contact contact) {
}
