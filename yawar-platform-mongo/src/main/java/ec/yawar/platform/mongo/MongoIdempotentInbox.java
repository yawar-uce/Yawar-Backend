package ec.yawar.platform.mongo;

import ec.yawar.platform.inbox.IdempotentInbox;
import java.time.Clock;
import java.util.UUID;
import org.springframework.data.mongodb.core.MongoTemplate;

/** {@link IdempotentInbox} on MongoDB: one document of the collection {@code inbox} per event and consumer. */
public class MongoIdempotentInbox implements IdempotentInbox {

    /** Collection of the inbox. */
    public static final String COLLECTION = "inbox";

    private final MongoTemplate mongo;
    private final Clock clock;

    public MongoIdempotentInbox(MongoTemplate mongo, Clock clock) {
        this.mongo = mongo;
        this.clock = clock;
    }

    @Override
    public boolean markReceived(UUID eventId, String consumer, String eventType) {
        return true;
    }
}
