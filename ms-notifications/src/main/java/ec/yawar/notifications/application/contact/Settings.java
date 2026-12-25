package ec.yawar.notifications.application.contact;

import ec.yawar.notifications.domain.appointment.Appointment;
import ec.yawar.notifications.domain.contact.Contact;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.util.List;

/**
 * Everything that is stored about a donor, except the messages.
 *
 * @param telegramAvailable   this environment has a bot
 * @param appointments        those to come, kept for their reminder
 * @param campaignInvitations false when the donor asked for no more invitations of campaigns
 */
public record Settings(Recipient recipient, Contact contact, boolean telegramAvailable,
        List<Appointment> appointments, boolean campaignInvitations) {
}
