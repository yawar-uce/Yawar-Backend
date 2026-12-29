package ec.yawar.platform.mongo;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;

/** The indexes of the collections {@code outbox} and {@code inbox}, declared here and created at startup. */
public class MongoPlatformIndexes {

    /** Pending messages in order; partial, so it stays small. */
    public static final String OUTBOX_PENDING = "ix_outbox_pending";
    /** Published messages by age, for the purge. */
    public static final String OUTBOX_PUBLISHED = "ix_outbox_published";
    /** Inbox documents by age, for the purge. */
    public static final String INBOX_RECEIVED = "ix_inbox_received";

    private final MongoTemplate mongo;

    public MongoPlatformIndexes(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    /** Creates the collections and the indexes that are missing; doing it again changes nothing. */
    public void ensure() {
        mongo.indexOps(MongoOutbox.COLLECTION).createIndex(new Index().on("createdAt", Sort.Direction.ASC)
                .named(OUTBOX_PENDING).partial(PartialIndexFilter.of(Criteria.where("pending").is(true))));
        mongo.indexOps(MongoOutbox.COLLECTION).createIndex(new Index().on("publishedAt", Sort.Direction.ASC)
                .named(OUTBOX_PUBLISHED).sparse());
        mongo.indexOps(MongoIdempotentInbox.COLLECTION).createIndex(new Index().on("receivedAt", Sort.Direction.ASC)
                .named(INBOX_RECEIVED));
    }
}
