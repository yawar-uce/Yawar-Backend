package ec.yawar.notifications.application.inbox;

import ec.yawar.notifications.application.Page;
import ec.yawar.notifications.application.RefusedException;
import ec.yawar.notifications.application.RefusedException.Refusal;
import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.domain.message.Audience;
import java.time.Clock;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The messages of a reader. Whose they are comes only from the token. */
@Service
public class Inbox {

    private static final String DONOR = "donor";
    private static final String HOSPITAL = "hospital";
    /** The form of a hospital code in ms-distribution. It is never corrected: another spelling is another hospital. */
    private static final Pattern SITE = Pattern.compile("(?=.{1,64}$)[a-z0-9]+(-[a-z0-9]+)*");

    private final InboxStore store;
    private final RecipientStore recipients;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    Inbox(InboxStore store, RecipientStore recipients, ApplicationEventPublisher events, Clock clock) {
        this.store = store;
        this.recipients = recipients;
        this.events = events;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Page<Entry> page(Reader reader, boolean onlyUnread, int page, int size) {
        Set<Audience> audiences = audiences(reader);
        return new Page<>(store.page(reader.userId(), audiences, onlyUnread, page, size), page, size,
                store.count(reader.userId(), audiences, onlyUnread));
    }

    @Transactional(readOnly = true)
    public long unread(Reader reader) {
        return unread(reader.userId(), audiences(reader));
    }

    @Transactional(readOnly = true)
    public long unread(String userId, Set<Audience> audiences) {
        return store.count(userId, audiences, true);
    }

    @Transactional(readOnly = true)
    public Optional<Entry> find(String userId, Set<Audience> audiences, UUID message) {
        return store.find(message, userId, audiences);
    }

    @Transactional
    public void read(Reader reader, UUID message) {
        if (!store.read(message, reader.userId(), audiences(reader), clock.instant())) {
            throw new RefusedException(Refusal.NOTIFICATION_NOT_FOUND);
        }
        events.publishEvent(InboxChange.readBy(reader.userId()));
    }

    @Transactional
    public void readAll(Reader reader) {
        store.readAll(reader.userId(), audiences(reader), clock.instant());
        events.publishEvent(InboxChange.readBy(reader.userId()));
    }

    /** A donor that is not known yet has none, so their inbox is empty until the registration arrives. */
    @Transactional(readOnly = true)
    public Set<Audience> audiences(Reader reader) {
        Set<Audience> audiences = new HashSet<>();
        for (String role : reader.roles()) {
            switch (role) {
                case DONOR -> recipients.findByUser(reader.userId())
                        .ifPresent(r -> audiences.add(Audience.donor(r.donorId())));
                case HOSPITAL -> audiences.add(Audience.hospital(site(reader)));
                default -> audiences.add(Audience.role(role));
            }
        }
        return audiences;
    }

    private static String site(Reader reader) {
        if (reader.site() == null || reader.site().isBlank()) {
            throw new RefusedException(Refusal.HOSPITAL_SITE_MISSING);
        }
        if (!SITE.matcher(reader.site()).matches()) {
            throw new RefusedException(Refusal.HOSPITAL_SITE_INVALID);
        }
        return reader.site();
    }
}
