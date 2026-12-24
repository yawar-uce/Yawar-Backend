package ec.yawar.notifications.application.inbox;

import ec.yawar.notifications.domain.message.Audience;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Port to the messages as their readers see them. */
public interface InboxStore {

    List<Entry> page(String userId, Set<Audience> audiences, boolean onlyUnread, int page, int size);

    /** Empty when there is no such message for those audiences. */
    Optional<Entry> find(UUID message, String userId, Set<Audience> audiences);

    long count(String userId, Set<Audience> audiences, boolean onlyUnread);

    /** @return false when there is no such message for those audiences */
    boolean read(UUID message, String userId, Set<Audience> audiences, Instant now);

    void readAll(String userId, Set<Audience> audiences, Instant now);
}
