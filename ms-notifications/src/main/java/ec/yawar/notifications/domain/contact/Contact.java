package ec.yawar.notifications.domain.contact;

import java.time.Instant;
import java.util.UUID;

/**
 * How to reach a donor.
 *
 * @param email    verified address of the account; null while none is known
 * @param chatId   linked Telegram chat; null without one
 * @param linkedAt when it was linked; null without one
 */
public record Contact(UUID donorId, Channel channel, String email, String chatId, Instant linkedAt, long version) {

    public static Contact none(UUID donorId) {
        return new Contact(donorId, Channel.EMAIL, null, null, null, 0);
    }

    /** The channel a message really goes out by; null when there is only the inbox. */
    public Channel effectiveChannel() {
        return channel;   // red: not implemented yet
    }

    public Contact choose(Channel chosen) {
        return this;   // red: not implemented yet
    }

    public Contact withEmail(String address) {
        return this;   // red: not implemented yet
    }

    public Contact link(String chat, Instant now) {
        return this;   // red: not implemented yet
    }

    /** The chat is forgotten; who had chosen Telegram goes back to email. */
    public Contact unlink() {
        return this;   // red: not implemented yet
    }

    /** Without the address and the chat: a record would write them in a log. */
    @Override
    public String toString() {
        return "Contact[" + donorId + ", " + channel + ", version " + version + "]";
    }
}
