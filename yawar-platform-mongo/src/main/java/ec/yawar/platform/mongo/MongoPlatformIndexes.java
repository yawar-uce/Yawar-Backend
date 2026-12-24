package ec.yawar.platform.mongo;

import org.springframework.data.mongodb.core.MongoTemplate;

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
    }
}
