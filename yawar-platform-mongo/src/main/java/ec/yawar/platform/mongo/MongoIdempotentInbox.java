package ec.yawar.platform.mongo;

import ec.yawar.platform.inbox.IdempotentInbox;
import java.time.Clock;
import java.util.Date;
import java.util.UUID;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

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

    /**
     * An upsert, not an insert: inside a transaction a duplicate-key error would abort the transaction, and the
     * duplicate must be answered, not thrown.
     */
    @Override
    public boolean markReceived(UUID eventId, String consumer, String eventType) {
        Query sameDelivery = Query.query(Criteria.where("_id").is(eventId + ":" + consumer));
        Update firstTime = new Update()
                .setOnInsert("eventId", eventId.toString())
                .setOnInsert("consumer", consumer)
                .setOnInsert("eventType", eventType)
                .setOnInsert("receivedAt", Date.from(clock.instant()));
        return mongo.upsert(sameDelivery, firstTime, COLLECTION).getUpsertedId() != null;
    }
}
