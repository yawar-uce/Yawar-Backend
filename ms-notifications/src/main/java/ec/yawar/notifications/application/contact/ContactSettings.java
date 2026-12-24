package ec.yawar.notifications.application.contact;

import ec.yawar.notifications.application.RefusedException;
import ec.yawar.notifications.application.RefusedException.Refusal;
import ec.yawar.notifications.application.appointment.AppointmentStore;
import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.application.telegram.TelegramBot;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.contact.Contact;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.time.Clock;
import java.time.Duration;
import java.util.OptionalLong;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The channel of the donor who asks. The user of the token leads to the donor; nobody names another one (T01). */
@Service
public class ContactSettings {

    private static final Duration SOON = Duration.ofSeconds(5);

    private final RecipientStore recipients;
    private final ContactStore contacts;
    private final AppointmentStore appointments;
    private final TelegramBot bot;
    private final Clock clock;

    ContactSettings(RecipientStore recipients, ContactStore contacts, AppointmentStore appointments,
            TelegramBot bot, Clock clock) {
        this.recipients = recipients;
        this.contacts = contacts;
        this.appointments = appointments;
        this.bot = bot;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Settings of(String userId) {
        Recipient recipient = recipients.findByUser(userId).orElseThrow(ContactSettings::notReady);
        return settings(recipient, contacts.find(recipient.donorId()));
    }

    /** @param version the one the donor read; empty when what was sent is not a version */
    @Transactional
    public Settings choose(String userId, OptionalLong version, Channel channel) {
        Recipient recipient = recipients.lockByUser(userId).orElseThrow(ContactSettings::notReady);
        Contact contact = contacts.find(recipient.donorId());
        if (version.isEmpty() || version.getAsLong() != contact.version()) {
            throw new RefusedException(Refusal.STALE_SETTINGS);
        }
        if (channel == Channel.TELEGRAM && contact.chatId() == null) {
            throw new RefusedException(Refusal.TELEGRAM_NOT_LINKED);
        }
        return settings(recipient, contact.channel() == channel ? contact : contacts.save(contact.choose(channel)));
    }

    private Settings settings(Recipient recipient, Contact contact) {
        return new Settings(recipient, contact, bot.available(),
                appointments.upcoming(recipient.donorId(), clock.instant()));
    }

    /**
     * Keeps the verified address of a token. While the donor is not known nothing is stored: the next request tries
     * again. After the account is deleted no donor has that user, so nothing comes back.
     */
    @Transactional
    public void rememberEmail(String userId, String email) {
        boolean known = recipients.findByUser(userId)
                .map(r -> email.equals(contacts.find(r.donorId()).email())).orElse(true);
        if (!known) {
            recipients.lockByUser(userId).ifPresent(r -> contacts.save(contacts.find(r.donorId()).withEmail(email)));
        }
    }

    public static RefusedException notReady() {
        return new RefusedException(Refusal.DONOR_NOT_READY, SOON);
    }
}
