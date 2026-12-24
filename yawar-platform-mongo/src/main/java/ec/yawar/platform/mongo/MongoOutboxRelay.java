package ec.yawar.platform.mongo;

import static ec.yawar.platform.mongo.MongoOutbox.COLLECTION;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.envelope.Exchanges;
import ec.yawar.platform.outbox.MessageRelay;
import ec.yawar.platform.support.PublisherConfirms;
import ec.yawar.platform.support.SafeErrors;
import ec.yawar.platform.tracing.Correlation;
import ec.yawar.platform.tracing.TraceContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import tools.jackson.databind.ObjectMapper;

/**
 * Publishes the pending documents of the MongoDB outbox to RabbitMQ, with the semantics of the PostgreSQL relay
 * ({@link ec.yawar.platform.outbox.OutboxRelay}): a message is marked as published only after the broker confirmed
 * it and, for a command, routed it to a queue; a failed message is tried again after 1 s, 2 s, 4 s … up to 60 s and is
 * never dropped; one that cannot even be built does not block the ones behind it. Delivery is at least once.
 *
 * <p><b>Several replicas.</b> MongoDB has no {@code FOR UPDATE SKIP LOCKED}, so a relay takes its batch with a
 * <em>lease</em>: one update writes its token and an expiry on the documents that are free, and the relay then
 * publishes only the documents that carry its token. Two relays never hold the same document, and when a relay dies
 * after taking a batch its documents are free again when the lease ends. Every later write names the token, so a
 * relay whose lease ran out cannot overwrite what the next owner did.
 *
 * <p>Time comes from the {@link Clock} of the service, not from the database.
 */
public class MongoOutboxRelay implements MessageRelay {

    private static final Logger log = LoggerFactory.getLogger(MongoOutboxRelay.class);
    private static final long MAX_BACKOFF_SECONDS = 60;

    private final MongoTemplate mongo;
    private final RabbitTemplate rabbitTemplate;
    private final EnvelopeCodec codec;
    private final String producer;
    private final int batchSize;
    private final Duration confirmTimeout;
    private final Duration lease;
    private final Clock clock;

    /**
     * @param rabbitTemplate a dedicated template with {@code mandatory=true}
     *                       ({@link PublisherConfirms#mandatoryTemplate})
     * @param lease          how long a relay keeps the messages it took; longer than {@code confirmTimeout}, or
     *                       another relay could take a batch that is still waiting for its confirms
     */
    public MongoOutboxRelay(MongoTemplate mongo, RabbitTemplate rabbitTemplate, EnvelopeCodec codec, String producer,
                            int batchSize, Duration confirmTimeout, Duration lease, Clock clock) {
        if (lease.compareTo(confirmTimeout) <= 0) {
            throw new IllegalArgumentException("the lease of the outbox relay (" + lease
                    + ") must be longer than the confirm timeout (" + confirmTimeout + ")");
        }
        this.mongo = mongo;
        this.rabbitTemplate = rabbitTemplate;
        this.codec = codec;
        this.producer = producer;
        this.batchSize = batchSize;
        this.confirmTimeout = confirmTimeout;
        this.lease = lease;
        this.clock = clock;
    }

    @Override
    public void verifyPublisherConfirms() {
        PublisherConfirms.verify(rabbitTemplate);
    }

    @Override
    public int relayOnce() {
        String token = UUID.randomUUID().toString();
        List<Document> rows = take(token);
        return rows.isEmpty() ? 0 : publish(rows, token);
    }

    /** Takes one batch for this relay and does nothing with it. @return the ids taken, the oldest first */
    List<String> claim() {
        return take(UUID.randomUUID().toString()).stream().map(row -> row.getString("_id")).toList();
    }

    private List<Document> take(String token) {
        Instant now = clock.instant();
        Query due = Query.query(free(now).and("pending").is(true).and("nextAttemptAt").lte(Date.from(now)))
                .with(Sort.by("createdAt")).limit(batchSize);
        due.fields().include("_id");
        List<String> ids = mongo.find(due, Document.class, COLLECTION).stream()
                .map(row -> row.getString("_id")).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        // Atomic per document: of two relays that saw the same document, only the first update still finds it free.
        mongo.updateMulti(Query.query(free(now).and("_id").in(ids).and("pending").is(true)),
                new Update().set("leaseOwner", token).set("leaseUntil", Date.from(now.plus(lease))), COLLECTION);
        return mongo.find(Query.query(Criteria.where("leaseOwner").is(token).and("pending").is(true))
                .with(Sort.by("createdAt")), Document.class, COLLECTION);
    }

    /** Nobody holds the document, or the lease of who held it ended. */
    private static Criteria free(Instant now) {
        return new Criteria().orOperator(
                Criteria.where("leaseUntil").exists(false),
                Criteria.where("leaseUntil").lte(Date.from(now)));
    }

    private int publish(List<Document> rows, String token) {
        List<InFlight> inFlight = new ArrayList<>(rows.size());
        for (Document row : rows) {
            try {
                CorrelationData correlation = new CorrelationData(row.getString("_id"));
                rabbitTemplate.send(row.getString("exchange"), row.getString("routingKey"), toMessage(row),
                        correlation);
                inFlight.add(new InFlight(row, correlation));
            } catch (RuntimeException e) {
                // Bad document (unreadable payload, invalid envelope) or broker error: try it again later and
                // keep publishing the others.
                markFailed(row, token, "send failed: " + SafeErrors.describe(e));
            }
        }
        long deadline = System.nanoTime() + confirmTimeout.toNanos();
        List<String> published = new ArrayList<>();
        for (InFlight f : inFlight) {
            PublisherConfirms.Result result = PublisherConfirms.await(f.correlation(), deadline);
            switch (result.outcome()) {
                case CONFIRMED -> published.add(f.row().getString("_id"));
                case UNROUTABLE -> {
                    if (Exchanges.COMMANDS.equals(f.row().getString("exchange"))) {
                        markFailed(f.row(), token, result.reason());
                    } else {
                        log.warn("Event {} ({}) has no subscriber queue yet; considered published",
                                f.row().getString("_id"), f.row().getString("eventType"));
                        published.add(f.row().getString("_id"));
                    }
                }
                case FAILED -> markFailed(f.row(), token, result.reason());
            }
        }
        if (!published.isEmpty()) {
            mongo.updateMulti(Query.query(Criteria.where("_id").in(published).and("leaseOwner").is(token)),
                    new Update().set("publishedAt", Date.from(clock.instant())).inc("attempts", 1)
                            .unset("pending").unset("leaseOwner").unset("leaseUntil").unset("lastError"),
                    COLLECTION);
        }
        log.debug("Outbox relay published {} of {} messages", published.size(), rows.size());
        return published.size();
    }

    private Message toMessage(Document row) {
        ObjectMapper mapper = codec.mapper();
        TraceContext trace = mapper.readValue(row.getString("traceContext"), TraceContext.class);
        UUID id = UUID.fromString(row.getString("_id"));
        // occurredAt = createdAt: the time the business transaction wrote the document.
        Instant createdAt = row.getDate("createdAt").toInstant();
        Envelope envelope = new Envelope(
                id, row.getString("eventType"), row.getString("aggregateId"), row.getLong("aggregateVersion"),
                createdAt, row.getInteger("schemaVersion"), trace.correlationId(), trace.causationId(),
                trace.traceparent(), producer, mapper.readTree(row.getString("payload")));
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setContentEncoding("UTF-8");
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        props.setMessageId(id.toString());
        props.setType(row.getString("eventType"));
        props.setAppId(producer);
        props.setTimestamp(Date.from(createdAt));
        props.setHeader(Correlation.AMQP_HEADER, trace.correlationId());
        if (trace.traceparent() != null) {
            props.setHeader(Correlation.TRACEPARENT, trace.traceparent());
        }
        return new Message(codec.write(envelope), props);
    }

    private void markFailed(Document row, String token, String error) {
        int attempts = row.getInteger("attempts", 0);
        long delay = Math.min(MAX_BACKOFF_SECONDS, 1L << Math.min(attempts, 6));
        mongo.updateFirst(Query.query(Criteria.where("_id").is(row.getString("_id")).and("leaseOwner").is(token)),
                new Update().inc("attempts", 1).set("lastError", error)
                        .set("nextAttemptAt", Date.from(clock.instant().plusSeconds(delay)))
                        .unset("leaseOwner").unset("leaseUntil"),
                COLLECTION);
        log.warn("Outbox message {} ({}) not published, attempt {}, retry in {} s: {}",
                row.getString("_id"), row.getString("eventType"), attempts + 1, delay, error);
    }

    private record InFlight(Document row, CorrelationData correlation) {
    }
}
