package ec.yawar.platform.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.outbox.OutboxMessage;
import ec.yawar.platform.tracing.Correlation;
import ec.yawar.platform.tracing.MdcTraceContextProvider;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.query.Query;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The relay, the purge and the indexes on a real MongoDB replica set and a real RabbitMQ. Time is a clock the test
 * moves: no test waits for a lease or a retry to come.
 */
class MongoOutboxRelayIT {

    private static final Instant NOW = Instant.parse("2027-01-11T15:00:00Z");
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(5);

    private final MongoFixture mongo = MongoFixture.database("relay_it");
    private final RabbitFixture rabbit = RabbitFixture.shared();
    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final EnvelopeCodec codec = new EnvelopeCodec(mapper);
    private final MutableClock clock = new MutableClock(NOW);
    private final MongoOutbox outbox =
            new MongoOutbox(mongo.template(), mapper, new MdcTraceContextProvider(), clock);
    private final MongoOutboxRelay relay = relay(rabbit.publisher(), 100);

    private MongoOutboxRelay relay(RabbitTemplate publisher, int batchSize) {
        return new MongoOutboxRelay(mongo.template(), publisher, codec, "it-service", batchSize, CONFIRM_TIMEOUT,
                LEASE, clock);
    }

    @BeforeEach
    void emptyDatabase() {
        mongo.clear();
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private UUID append(OutboxMessage message) {
        return mongo.tx().execute(status -> outbox.append(message));
    }

    private Document stored(UUID id) {
        return mongo.template().findById(id.toString(), Document.class, MongoOutbox.COLLECTION);
    }

    /** Everything a capture queue holds right now. */
    private List<Envelope> drain(String queue) {
        List<Envelope> received = new ArrayList<>();
        Message message;
        while ((message = rabbit.reader().receive(queue, 500)) != null) {
            received.add(codec.read(message.getBody()));
        }
        return received;
    }

    // --- Publishing -----------------------------------------------------------------------------------

    @Test
    void aPendingMessageIsPublishedWithItsEnvelopeAndMarkedOnlyThen() {
        String queue = rabbit.captureQueue("it.relay.published");
        MDC.put(Correlation.MDC_CORRELATION_ID, "req-8812");
        MDC.put(Correlation.MDC_TRACEPARENT, TRACEPARENT);
        UUID id = append(OutboxMessage.event("it.relay.published", "campaign", "C-42", 3, Map.of("campaignId", "C-42"))
                .withCausationId("cmd-1"));
        MDC.clear();
        clock.advance(Duration.ofSeconds(2));

        assertThat(relay.relayOnce()).as("messages published").isEqualTo(1);

        Message message = rabbit.reader().receive(queue, 2000);
        assertThat(message).as("the message in the queue").isNotNull();
        Envelope envelope = codec.read(message.getBody());
        assertThat(envelope.eventId()).isEqualTo(id);
        assertThat(envelope.eventType()).isEqualTo("it.relay.published");
        assertThat(envelope.aggregateId()).isEqualTo("C-42");
        assertThat(envelope.aggregateVersion()).isEqualTo(3);
        assertThat(envelope.occurredAt()).as("occurredAt is when the transaction wrote it").isEqualTo(NOW);
        assertThat(envelope.schemaVersion()).isEqualTo(1);
        assertThat(envelope.correlationId()).isEqualTo("req-8812");
        assertThat(envelope.causationId()).isEqualTo("cmd-1");
        assertThat(envelope.traceparent()).isEqualTo(TRACEPARENT);
        assertThat(envelope.producer()).isEqualTo("it-service");
        assertThat(envelope.payload().get("campaignId").asString()).isEqualTo("C-42");
        MessageProperties props = message.getMessageProperties();
        assertThat(props.getMessageId()).isEqualTo(id.toString());
        assertThat(props.getType()).isEqualTo("it.relay.published");
        assertThat(props.getAppId()).isEqualTo("it-service");
        assertThat(props.<String>getHeader(Correlation.AMQP_HEADER)).isEqualTo("req-8812");
        assertThat(props.<String>getHeader(Correlation.TRACEPARENT)).isEqualTo(TRACEPARENT);

        Document row = stored(id);
        assertThat(row.getDate("publishedAt")).isEqualTo(Date.from(NOW.plusSeconds(2)));
        assertThat(row.get("pending")).as("pending").isNull();
        assertThat(row.getInteger("attempts")).isEqualTo(1);
        assertThat(row.get("leaseOwner")).isNull();
        assertThat(row.get("leaseUntil")).isNull();
        assertThat(relay.relayOnce()).as("a second run finds nothing").isZero();
    }

    @Test
    void whileTheBrokerIsDownNothingIsLostAndTheWaitGrows() {
        String queue = rabbit.captureQueue("it.relay.down");
        UUID id = append(OutboxMessage.event("it.relay.down", "campaign", "C-1", 1, Map.of()));
        MongoOutboxRelay withoutBroker = relay(RabbitFixture.publisherToABrokerThatIsDown(), 100);

        assertThat(withoutBroker.relayOnce()).isZero();

        Document row = stored(id);
        assertThat(row.getBoolean("pending")).isTrue();
        assertThat(row.get("publishedAt")).isNull();
        assertThat(row.getInteger("attempts")).isEqualTo(1);
        assertThat(row.getString("lastError")).isNotBlank();
        assertThat(row.getDate("nextAttemptAt")).as("first wait: 1 s").isEqualTo(Date.from(NOW.plusSeconds(1)));
        assertThat(row.get("leaseOwner")).as("the failed message is released").isNull();

        assertThat(relay.relayOnce()).as("not due yet, even for a relay that could publish").isZero();
        assertThat(stored(id).getInteger("attempts")).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1));
        assertThat(withoutBroker.relayOnce()).isZero();
        row = stored(id);
        assertThat(row.getInteger("attempts")).isEqualTo(2);
        assertThat(row.getDate("nextAttemptAt")).as("second wait: 2 s").isEqualTo(Date.from(NOW.plusSeconds(3)));

        clock.advance(Duration.ofSeconds(2));
        assertThat(relay.relayOnce()).as("the broker is back").isEqualTo(1);
        assertThat(drain(queue)).extracting(Envelope::eventId).containsExactly(id);
        row = stored(id);
        assertThat(row.get("pending")).isNull();
        assertThat(row.get("lastError")).isNull();
        assertThat(row.getInteger("attempts")).isEqualTo(3);
    }

    @Test
    void theWaitBetweenAttemptsNeverPassesOneMinute() {
        UUID id = append(OutboxMessage.event("it.relay.down", "campaign", "C-1", 1, Map.of()));
        MongoOutboxRelay withoutBroker = relay(RabbitFixture.publisherToABrokerThatIsDown(), 100);

        for (int attempt = 1; attempt <= 8; attempt++) {
            assertThat(withoutBroker.relayOnce()).isZero();
            Date next = stored(id).getDate("nextAttemptAt");
            long wait = Duration.between(clock.instant(), next.toInstant()).toSeconds();
            assertThat(wait).as("wait after attempt %d", attempt).isEqualTo(Math.min(60, 1L << (attempt - 1)));
            clock.advance(Duration.ofSeconds(wait));
        }
    }

    @Test
    void aCommandNobodyCanReceiveIsRetriedNotLost() {
        UUID id = append(OutboxMessage.command("nobody.listens", "audience", "A-1", 1, Map.of()));

        assertThat(relay.relayOnce()).isZero();

        Document row = stored(id);
        assertThat(row.getBoolean("pending")).isTrue();
        assertThat(row.getString("lastError")).startsWith("unroutable");
        assertThat(row.getInteger("attempts")).isEqualTo(1);
    }

    @Test
    void anEventWithoutSubscribersIsConsideredPublished() {
        UUID id = append(OutboxMessage.event("it.relay.nobody.subscribes", "campaign", "C-9", 1, Map.of()));

        assertThat(relay.relayOnce()).isEqualTo(1);

        assertThat(stored(id).getDate("publishedAt")).isNotNull();
    }

    @Test
    void aMessageThatCannotBeBuiltIsRetriedAndDoesNotBlockTheOthers() {
        String queue = rabbit.captureQueue("it.relay.mixed");
        UUID broken = append(OutboxMessage.event("it.relay.mixed", "campaign", "C-1", 1, Map.of()));
        mongo.template().getCollection(MongoOutbox.COLLECTION).updateOne(new Document("_id", broken.toString()),
                new Document("$set", new Document("payload", "{not json")));
        clock.advance(Duration.ofMillis(5));
        UUID good = append(OutboxMessage.event("it.relay.mixed", "campaign", "C-2", 1, Map.of()));

        assertThat(relay.relayOnce()).isEqualTo(1);

        assertThat(drain(queue)).extracting(Envelope::eventId).containsExactly(good);
        assertThat(stored(broken).getBoolean("pending")).isTrue();
        assertThat(stored(broken).getString("lastError")).startsWith("send failed");
    }

    // --- Several relays -------------------------------------------------------------------------------

    @Test
    void relaysRunningAtOnceNeverPublishTheSameMessageTwice() throws Exception {
        String queue = rabbit.captureQueue("it.relay.burst");
        int total = 300;
        mongo.tx().executeWithoutResult(status -> {
            for (int i = 0; i < total; i++) {
                outbox.append(OutboxMessage.event("it.relay.burst", "unit", "U-" + i, 1, Map.of("n", i)));
            }
        });

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<Integer>> runs = new ArrayList<>();
        for (int replica = 0; replica < 4; replica++) {
            MongoOutboxRelay oneReplica = relay(rabbit.publisher(), 25);
            runs.add(pool.submit(() -> {
                int published = 0;
                int now;
                while ((now = oneReplica.relayOnce()) > 0) {
                    published += now;
                }
                return published;
            }));
        }
        int published = 0;
        for (Future<Integer> run : runs) {
            published += run.get();
        }
        pool.shutdown();
        // A replica stops when it finds nothing free; whatever was left is taken by one more run.
        int rest;
        while ((rest = relay.relayOnce()) > 0) {
            published += rest;
        }

        List<Envelope> received = drain(queue);
        Set<UUID> distinct = new HashSet<>();
        received.forEach(envelope -> distinct.add(envelope.eventId()));
        assertThat(published).as("messages the relays say they published").isEqualTo(total);
        assertThat(received).as("messages in the queue").hasSize(total);
        assertThat(distinct).as("different messages in the queue").hasSize(total);
    }

    @Test
    void aRelayThatDiesHalfwayReleasesItsMessagesWhenItsLeaseEnds() {
        String queue = rabbit.captureQueue("it.relay.lease");
        for (int i = 0; i < 3; i++) {
            append(OutboxMessage.event("it.relay.lease", "unit", "U-" + i, 1, Map.of()));
            clock.advance(Duration.ofMillis(5));
        }
        MongoOutboxRelay dying = relay(rabbit.publisher(), 100);

        List<String> taken = dying.claim();   // ...and the process dies before publishing

        assertThat(taken).as("messages the dying relay took").hasSize(3);
        assertThat(relay.relayOnce()).as("another relay while the lease lasts").isZero();
        assertThat(drain(queue)).isEmpty();

        clock.advance(LEASE.minusSeconds(1));
        assertThat(relay.relayOnce()).as("one second before the lease ends").isZero();

        clock.advance(Duration.ofSeconds(1));
        assertThat(relay.relayOnce()).as("the lease ended").isEqualTo(3);
        assertThat(drain(queue)).hasSize(3);
    }

    @Test
    void aLeaseShorterThanTheConfirmTimeoutIsRefused() {
        assertThatThrownBy(() -> new MongoOutboxRelay(mongo.template(), rabbit.publisher(), codec, "it-service", 100,
                Duration.ofSeconds(5), Duration.ofSeconds(5), clock))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lease");
    }

    // --- Purge and indexes ----------------------------------------------------------------------------

    @Test
    void thePurgeDeletesOldPublishedMessagesAndOldInboxDocumentsOnly() {
        MongoIdempotentInbox inbox = new MongoIdempotentInbox(mongo.template(), clock);
        MongoPurge purge = new MongoPurge(mongo.template(), clock, Duration.ofDays(7), Duration.ofDays(30));
        UUID oldPublished = append(OutboxMessage.event("it.relay.purge", "campaign", "C-old", 1, Map.of()));
        UUID oldEvent = UUID.randomUUID();
        mongo.tx().executeWithoutResult(status -> inbox.markReceived(oldEvent, "campaigns.alerts", "it.event"));
        assertThat(relay.relayOnce()).isEqualTo(1);

        clock.advance(Duration.ofDays(7).plusSeconds(1));
        UUID neverPublished = append(OutboxMessage.command("nobody.listens", "audience", "A-1", 1, Map.of()));
        assertThat(purge.purge()).as("after 7 days: the published message").isEqualTo(1);
        assertThat(stored(oldPublished)).isNull();
        assertThat(mongo.template().count(new Query(), MongoIdempotentInbox.COLLECTION)).isEqualTo(1);

        clock.advance(Duration.ofDays(23));
        assertThat(purge.purge()).as("after 30 days: the inbox document").isEqualTo(1);
        assertThat(mongo.template().count(new Query(), MongoIdempotentInbox.COLLECTION)).isZero();
        assertThat(stored(neverPublished)).as("a pending message is never purged").isNotNull();
    }

    @Test
    void theIndexesAreDeclaredAndCreatingThemTwiceChangesNothing() {
        MongoPlatformIndexes indexes = new MongoPlatformIndexes(mongo.template());

        indexes.ensure();
        indexes.ensure();

        assertThat(mongo.template().indexOps(MongoOutbox.COLLECTION).getIndexInfo()).extracting(IndexInfo::getName)
                .contains(MongoPlatformIndexes.OUTBOX_PENDING, MongoPlatformIndexes.OUTBOX_PUBLISHED);
        assertThat(mongo.template().indexOps(MongoIdempotentInbox.COLLECTION).getIndexInfo())
                .extracting(IndexInfo::getName).contains(MongoPlatformIndexes.INBOX_RECEIVED);
        IndexInfo pending = mongo.template().indexOps(MongoOutbox.COLLECTION).getIndexInfo().stream()
                .filter(index -> index.getName().equals(MongoPlatformIndexes.OUTBOX_PENDING)).findFirst().orElseThrow();
        assertThat(pending.getPartialFilterExpression()).as("the pending index is partial").contains("pending");
    }
}
