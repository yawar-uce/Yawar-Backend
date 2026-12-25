package ec.yawar.analytics.application.publication;

import ec.yawar.analytics.domain.publication.Publication;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Publishes what waits to be published, the oldest first, and marks each message once the broker confirmed it.
 *
 * <p>This is what the service has instead of a transactional outbox. If it stops before publishing, the message
 * still waits and the next round publishes it. If it stops after publishing and before marking, or two replicas take
 * the same message, the message goes out more than once, always with the same id: consumers drop the repeated one.
 */
@Service
public class PublicationRelay {

    static final int BATCH = 100;
    private static final Logger log = LoggerFactory.getLogger(PublicationRelay.class);

    private final PublicationStore store;
    private final EventPublisher publisher;
    private final Clock clock;

    public PublicationRelay(PublicationStore store, EventPublisher publisher, Clock clock) {
        this.store = store;
        this.publisher = publisher;
        this.clock = clock;
    }

    /**
     * One round. It stops at the first message the broker does not confirm, so nothing overtakes it.
     *
     * @return how many messages were published and marked
     * @throws ec.yawar.analytics.application.indicators.AnalyticsUnavailableException the database cannot answer now
     */
    public int relay() {
        int done = 0;
        List<Publication> pending;
        do {
            pending = store.pending(BATCH);
            for (Publication publication : pending) {
                try {
                    publisher.publish(publication);
                } catch (PublicationFailedException e) {
                    log.warn("{} {} was not published ({}); it waits for the next round", publication.eventType(),
                            publication.eventId(), e.getMessage());
                    return done;
                }
                store.published(publication, clock.instant());
                done++;
            }
        } while (pending.size() == BATCH);
        return done;
    }
}
