package ec.yawar.platform.mongo;

import ec.yawar.platform.outbox.Purge;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/** Deletes the published outbox documents and the inbox documents that are older than their retention. */
public class MongoPurge implements Purge {

    private final MongoTemplate mongo;
    private final Clock clock;
    private final Duration outboxRetention;
    private final Duration inboxRetention;

    public MongoPurge(MongoTemplate mongo, Clock clock, Duration outboxRetention, Duration inboxRetention) {
        this.mongo = mongo;
        this.clock = clock;
        this.outboxRetention = outboxRetention;
        this.inboxRetention = inboxRetention;
    }

    /**
     * Two deletes by age. They need no lock between replicas: deleting what another replica already deleted changes
     * nothing. A pending message has no {@code publishedAt} and is never deleted.
     */
    @Override
    public int purge() {
        Instant now = clock.instant();
        long outbox = mongo.remove(Query.query(Criteria.where("publishedAt").lt(Date.from(now.minus(outboxRetention)))),
                MongoOutbox.COLLECTION).getDeletedCount();
        long inbox = mongo.remove(Query.query(Criteria.where("receivedAt").lt(Date.from(now.minus(inboxRetention)))),
                MongoIdempotentInbox.COLLECTION).getDeletedCount();
        return Math.toIntExact(outbox + inbox);
    }
}
