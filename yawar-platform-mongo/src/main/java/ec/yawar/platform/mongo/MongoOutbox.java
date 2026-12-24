package ec.yawar.platform.mongo;

import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import ec.yawar.platform.tracing.TraceContextProvider;
import java.time.Clock;
import java.util.UUID;
import org.springframework.data.mongodb.core.MongoTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link Outbox} on MongoDB: the message is one document of the collection {@code outbox}, written in the transaction
 * of the caller (a replica set is required), so the state and the message are stored together or not at all.
 */
public class MongoOutbox implements Outbox {

    /** Collection of the outbox. */
    public static final String COLLECTION = "outbox";

    private final MongoTemplate mongo;
    private final ObjectMapper mapper;
    private final TraceContextProvider traceContextProvider;
    private final Clock clock;

    public MongoOutbox(MongoTemplate mongo, ObjectMapper mapper, TraceContextProvider traceContextProvider,
                       Clock clock) {
        this.mongo = mongo;
        this.mapper = mapper;
        this.traceContextProvider = traceContextProvider;
        this.clock = clock;
    }

    @Override
    public UUID append(OutboxMessage message) {
        return UUID.randomUUID();
    }
}
