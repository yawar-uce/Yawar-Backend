package ec.yawar.notifications.application.inbox;

import ec.yawar.notifications.domain.message.Audience;
import java.util.List;
import java.util.UUID;

/**
 * Something changed in an inbox. Published inside the transaction and told after it. Only ids: the text is read again by
 * who shows it.
 *
 * @param message   the new or rewritten message; null when somebody only read theirs
 * @param audiences whose it is
 * @param userId    who read their messages; null when there is a message
 */
public record InboxChange(UUID message, List<Audience> audiences, String userId) {

    public static InboxChange message(UUID id, List<Audience> audiences) {
        return new InboxChange(id, audiences, null);
    }

    public static InboxChange readBy(String userId) {
        return new InboxChange(null, List.of(), userId);
    }
}
