package ec.yawar.platform.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.platform.outbox.OutboxMessage;
import ec.yawar.platform.tracing.Correlation;
import ec.yawar.platform.tracing.MdcTraceContextProvider;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** The outbox and the inbox on a real MongoDB replica set: what a transaction keeps and what it takes back. */
class MongoOutboxInboxIT {

    private static final Instant NOW = Instant.parse("2027-01-11T15:00:00Z");
    private static final String STATE = "it_state";

    private final MongoFixture mongo = MongoFixture.database("outbox_inbox_it");
    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final MutableClock clock = new MutableClock(NOW);
    private final MongoOutbox outbox =
            new MongoOutbox(mongo.template(), mapper, new MdcTraceContextProvider(), clock);
    private final MongoIdempotentInbox inbox = new MongoIdempotentInbox(mongo.template(), clock);

    @BeforeEach
    void emptyDatabase() {
        mongo.clear();
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private Document stored(UUID id) {
        return mongo.template().findById(id.toString(), Document.class, MongoOutbox.COLLECTION);
    }

    private long count(String collection) {
        return mongo.template().count(new Query(), collection);
    }

    // --- Outbox ---------------------------------------------------------------------------------------

    @Test
    void aCommittedMessageIsStoredPendingWithItsEnvelopeDataAndTrace() {
        MDC.put(Correlation.MDC_CORRELATION_ID, "req-8812");

        UUID id = mongo.tx().execute(status -> outbox.append(
                OutboxMessage.event("it.campaign.launched", "campaign", "C-42", 3, Map.of("campaignId", "C-42"))
                        .withCausationId("cmd-1")));

        Document row = stored(id);
        assertThat(row).as("the outbox document").isNotNull();
        assertThat(row.getString("eventType")).isEqualTo("it.campaign.launched");
        assertThat(row.getString("exchange")).isEqualTo("yawar.events");
        assertThat(row.getString("routingKey")).isEqualTo("it.campaign.launched");
        assertThat(row.getString("aggregateType")).isEqualTo("campaign");
        assertThat(row.getString("aggregateId")).isEqualTo("C-42");
        assertThat(row.getLong("aggregateVersion")).isEqualTo(3L);
        assertThat(row.getInteger("schemaVersion")).isEqualTo(1);
        assertThat(row.getBoolean("pending")).isTrue();
        assertThat(row.getInteger("attempts")).isZero();
        assertThat(row.getDate("createdAt")).isEqualTo(Date.from(NOW));
        assertThat(row.getDate("nextAttemptAt")).isEqualTo(Date.from(NOW));
        assertThat(row.get("publishedAt")).isNull();
        JsonNode payload = mapper.readTree(row.getString("payload"));
        assertThat(payload.get("campaignId").asString()).isEqualTo("C-42");
        JsonNode trace = mapper.readTree(row.getString("traceContext"));
        assertThat(trace.get("correlationId").asString()).isEqualTo("req-8812");
        assertThat(trace.get("causationId").asString()).isEqualTo("cmd-1");
    }

    @Test
    void anExceptionLeavesNeitherTheStateNorTheMessage() {
        assertThatThrownBy(() -> mongo.tx().executeWithoutResult(status -> {
            mongo.template().insert(new Document("_id", "C-1").append("status", "ACTIVE"), STATE);
            outbox.append(OutboxMessage.event("it.campaign.launched", "campaign", "C-1", 1, Map.of()));
            throw new IllegalStateException("business rule failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(count(STATE)).as("state documents").isZero();
        assertThat(count(MongoOutbox.COLLECTION)).as("outbox documents").isZero();
    }

    @Test
    void theStateAndTheMessageAreCommittedTogether() {
        mongo.tx().executeWithoutResult(status -> {
            mongo.template().insert(new Document("_id", "C-2").append("status", "ACTIVE"), STATE);
            outbox.append(OutboxMessage.event("it.campaign.launched", "campaign", "C-2", 1, Map.of()));
        });

        assertThat(count(STATE)).as("state documents").isEqualTo(1);
        assertThat(mongo.template().count(Query.query(Criteria.where("aggregateId").is("C-2")),
                MongoOutbox.COLLECTION)).as("outbox documents").isEqualTo(1);
    }

    @Test
    void appendOutsideATransactionIsRejected() {
        assertThatThrownBy(() -> outbox.append(OutboxMessage.event("it.x", "campaign", "C-3", 1, Map.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("transaction");
        assertThat(count(MongoOutbox.COLLECTION)).isZero();
    }

    // --- Inbox ----------------------------------------------------------------------------------------

    private boolean receive(UUID eventId, String consumer) {
        return Boolean.TRUE.equals(mongo.tx().execute(status -> inbox.markReceived(eventId, consumer, "it.event")));
    }

    @Test
    void theFirstDeliveryIsNewAndTheNextOnesAreDuplicates() {
        UUID eventId = UUID.randomUUID();

        assertThat(receive(eventId, "campaigns.alerts")).as("first delivery").isTrue();
        assertThat(receive(eventId, "campaigns.alerts")).as("second delivery").isFalse();
        assertThat(receive(eventId, "campaigns.alerts")).as("third delivery").isFalse();

        assertThat(count(MongoIdempotentInbox.COLLECTION)).isEqualTo(1);
        Document row = mongo.template().findOne(new Query(), Document.class, MongoIdempotentInbox.COLLECTION);
        assertThat(row.getString("eventId")).isEqualTo(eventId.toString());
        assertThat(row.getString("consumer")).isEqualTo("campaigns.alerts");
        assertThat(row.getString("eventType")).isEqualTo("it.event");
        assertThat(row.getDate("receivedAt")).isEqualTo(Date.from(NOW));
    }

    @Test
    void theSameEventIsNewForAnotherConsumer() {
        UUID eventId = UUID.randomUUID();

        assertThat(receive(eventId, "campaigns.alerts")).isTrue();
        assertThat(receive(eventId, "campaigns.donors")).isTrue();

        assertThat(count(MongoIdempotentInbox.COLLECTION)).isEqualTo(2);
    }

    @Test
    void aDeliveryWhoseTransactionFailedIsForgotten() {
        UUID eventId = UUID.randomUUID();

        assertThatThrownBy(() -> mongo.tx().executeWithoutResult(status -> {
            inbox.markReceived(eventId, "campaigns.alerts", "it.event");
            throw new IllegalStateException("handle failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(count(MongoIdempotentInbox.COLLECTION)).as("inbox documents after the rollback").isZero();
        assertThat(receive(eventId, "campaigns.alerts")).as("the retry is a first delivery").isTrue();
    }
}
