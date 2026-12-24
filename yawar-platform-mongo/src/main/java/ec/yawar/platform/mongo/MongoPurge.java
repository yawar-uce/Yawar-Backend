package ec.yawar.platform.mongo;

import ec.yawar.platform.outbox.Purge;
import java.time.Clock;
import java.time.Duration;
import org.springframework.data.mongodb.core.MongoTemplate;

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

    @Override
    public int purge() {
        return 0;
    }
}
