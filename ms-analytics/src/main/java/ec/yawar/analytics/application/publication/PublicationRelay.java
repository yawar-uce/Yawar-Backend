package ec.yawar.analytics.application.publication;

import java.time.Clock;
import org.springframework.stereotype.Service;

/** Publishes what waits to be published and marks it. */
@Service
public class PublicationRelay {

    static final int BATCH = 100;

    public PublicationRelay(PublicationStore store, EventPublisher publisher, Clock clock) {
        // Nothing yet.
    }

    /** @return how many messages were published and marked */
    public int relay() {
        return 0;
    }
}
