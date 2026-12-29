package ec.yawar.platform.mongo;

import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import ec.yawar.platform.tracing.TraceContextProvider;
import ec.yawar.platform.tracing.TraceContext;
import java.time.Clock;
import java.util.Date;
import java.util.UUID;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link Outbox} on MongoDB: the message is one document of the collection {@code outbox}, written in the transaction
 * of the caller (a replica set is required), so the state and the message are stored together or not at all.
 *
 * <p>The document: {@code _id} (the event id, as text), the members of the message, {@code payload} and
 * {@code traceContext} as JSON text (exactly what will be published), {@code createdAt}, {@code attempts},
 * {@code nextAttemptAt} and {@code pending}, which is true until the broker confirms the message; then
 * {@code publishedAt} takes its place.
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
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "Outbox.append must run inside the business transaction (@Transactional)");
        }
        UUID id = UUID.randomUUID();
        TraceContext trace = traceContextProvider.current();
        if (message.causationId() != null) {
            trace = trace.withCausationId(message.causationId());
        }
        Date now = Date.from(clock.instant());
        mongo.insert(new Document("_id", id.toString())
                .append("aggregateType", message.aggregateType())
                .append("aggregateId", message.aggregateId())
                .append("aggregateVersion", message.aggregateVersion())
                .append("eventType", message.eventType())
                .append("exchange", message.exchange())
                .append("routingKey", message.routingKey())
                .append("schemaVersion", message.schemaVersion())
                .append("payload", mapper.writeValueAsString(message.payload()))
                .append("traceContext", mapper.writeValueAsString(trace))
                .append("createdAt", now)
                .append("pending", true)
                .append("attempts", 0)
                .append("nextAttemptAt", now), COLLECTION);
        return id;
    }
}
