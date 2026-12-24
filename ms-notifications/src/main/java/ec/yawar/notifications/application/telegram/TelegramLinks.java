package ec.yawar.notifications.application.telegram;

import ec.yawar.notifications.application.RefusedException;
import ec.yawar.notifications.application.RefusedException.Refusal;
import ec.yawar.notifications.application.contact.ContactSettings;
import ec.yawar.notifications.application.contact.ContactStore;
import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.domain.contact.Contact;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Links a Telegram chat to a donor. A bot cannot write to a phone number, so the donor opens the bot with a one-time code
 * that this service gave to the signed-in user.
 */
@Service
public class TelegramLinks {

    static final Duration VALID = Duration.ofMinutes(10);
    static final int PER_HOUR = 5;
    private static final int CODE_BYTES = 32;

    /** @param url holds the code: it is never logged */
    public record Link(String url, Instant expiresAt) {
    }

    private final TelegramBot bot;
    private final RecipientStore recipients;
    private final ContactStore contacts;
    private final LinkStore links;
    private final LinkAttempts attempts;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    TelegramLinks(TelegramBot bot, RecipientStore recipients, ContactStore contacts, LinkStore links,
            LinkAttempts attempts, Clock clock) {
        this.bot = bot;
        this.recipients = recipients;
        this.contacts = contacts;
        this.links = links;
        this.attempts = attempts;
        this.clock = clock;
    }

    /** A new link closes the one before. The lock of the donor keeps two requests from passing the limit together. */
    @Transactional
    public Link create(String userId) {
        if (!bot.available()) {
            throw new RefusedException(Refusal.TELEGRAM_NOT_AVAILABLE);
        }
        UUID donor = lock(userId).donorId();
        Instant now = clock.instant();
        Instant hourAgo = now.minus(Duration.ofHours(1));
        List<Instant> lastHour = links.createdSince(donor, hourAgo);
        if (lastHour.size() >= PER_HOUR) {
            throw new RefusedException(Refusal.TELEGRAM_LINK_LIMIT, Duration.between(hourAgo, lastHour.getFirst()));
        }
        byte[] bytes = new byte[CODE_BYTES];
        random.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        links.close(donor, now);
        links.add(hash(code), donor, now, now.plus(VALID));
        return new Link(bot.linkFor(code), now.plus(VALID));
    }

    /** @return whether the chat is linked now. Why it is not stays here: the chat always gets the same answer */
    @Transactional
    public boolean open(String code, String chatId) {
        if (attempts.tooMany(chatId)) {
            return false;
        }
        Instant now = clock.instant();
        Optional<Recipient> donor = links.use(hash(code), now).map(recipients::lock).filter(r -> !r.erased());
        donor.ifPresentOrElse(r -> contacts.save(contacts.find(r.donorId()).link(chatId, now)),
                () -> attempts.failed(chatId));
        return donor.isPresent();
    }

    @Transactional
    public void remove(String userId) {
        UUID donor = lock(userId).donorId();
        links.close(donor, clock.instant());
        Contact contact = contacts.find(donor);
        if (contact.chatId() != null) {
            contacts.save(contact.unlink());
        }
    }

    private Recipient lock(String userId) {
        return recipients.lockByUser(userId).orElseThrow(ContactSettings::notReady);
    }

    private static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
