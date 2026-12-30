package ec.yawar.analytics.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.application.ingest.EventReading;
import ec.yawar.analytics.domain.event.AllowedFields;
import ec.yawar.analytics.domain.event.StoredEvent;
import ec.yawar.platform.envelope.Envelope;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** From RabbitMQ to the history, as {@code docs/asyncapi/ms-analytics.yaml} says. */
class EventIngestionIT extends AbstractAnalyticsIT {

    private static final String QUEUE = "analytics.events";
    private static final String RETRY = "analytics.events.retry";
    private static final String DLQ = "analytics.events.dlq";
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final String DONOR = "5b0c2a0e-9d0f-4d5e-8a55-0d7f3c1e9a11";
    private static final String USER = "f1a6c7d2-33b4-4f0e-9c7a-6a2b8d4e5f60";
    private static final String[] SERVICES = {"donors.#", "appointments.#", "inventory.#", "coldchain.#",
        "distribution.#", "notifications.#", "campaigns.#"};

    @Autowired AmqpAdmin admin;
    @Autowired ObjectProvider<Declarables> topology;
    @Autowired EventReading reading;
    @Autowired CachingConnectionFactory connectionFactory;
    @Autowired ObjectMapper mapper;

    @Test
    void theQueueListensToTheSevenServicesAndNeverToTheEventsOfAnalytics() {
        Set<String> declared = new TreeSet<>();
        topology.forEach(declarables -> declarables.getDeclarablesByType(Binding.class).stream()
                .filter(binding -> QUEUE.equals(binding.getDestination())).forEach(b -> declared.add(b.getRoutingKey())));
        Set<String> onTheBroker = new TreeSet<>();
        management("/api/queues/%2F/" + QUEUE + "/bindings").forEach(binding -> {
            if ("yawar.events".equals(binding.path("source").asString())) {
                onTheBroker.add(binding.path("routing_key").asString());
            }
        });

        assertThat(declared).containsExactlyInAnyOrder(SERVICES);
        assertThat(onTheBroker).containsExactlyInAnyOrder(SERVICES);
        assertThat(depth(RETRY)).as("the retry queue exists").isGreaterThanOrEqualTo(0);
        assertThat(depth(DLQ)).as("the dead letter queue exists").isGreaterThanOrEqualTo(0);
        assertThat(management("/api/queues/%2F/" + QUEUE).path("type").asString()).isEqualTo("quorum");
    }

    @Test
    void anEventOfAnalyticsItselfIsNotHistory() {
        String correlation = correlation();

        publish(envelope("analytics.shortage.predicted", "REAL:O_NEG:RBC:2090-03-06", correlation, Map.of("demo", false)));
        publish(envelope("inventory.unit.expired", "u-1", correlation, Map.of("unitId", "u-1")));

        eventually(WAIT, () -> assertThat(count(correlation)).isEqualTo(1));
        assertThat(types(correlation)).containsExactly("inventory.unit.expired");
    }

    @Test
    void anEventOfEachOfTheSevenServicesIsStoredWithWhatIsAllowed() {
        String correlation = correlation();
        List<String> types = List.of("donors.consent.granted", "appointments.appointment.booked",
                "inventory.unit.available", "coldchain.excursion.closed", "distribution.request.created",
                "notifications.notification.sent", "campaigns.campaign.launched");

        types.forEach(type -> publish(envelope(type, "agg-" + type, correlation,
                Map.of("bloodType", "O_NEG", "pointId", "p-1", "channel", "EMAIL", "purpose", "CAMPAIGNS",
                        "fridgeId", "f-1", "pointName", "Cruz Roja", "label", "Nevera 3", "donorId", DONOR))));

        eventually(WAIT, () -> assertThat(count(correlation)).isEqualTo(7));
        assertThat(types(correlation)).containsExactlyInAnyOrderElementsOf(types);
        Map<String, JsonNode> rows = new LinkedHashMap<>();
        rows(correlation).forEach(row -> rows.put(row.path("event_type").asString(), row));
        assertThat(rows.get("inventory.unit.available").path("payload").asString())
                .isEqualTo("{\"bloodType\":\"O_NEG\",\"fridgeId\":\"f-1\"}");
        assertThat(rows.get("inventory.unit.available").path("producer").asString()).isEqualTo("ms-inventory");
        assertThat(rows.get("inventory.unit.available").path("aggregate_id").asString())
                .isEqualTo("agg-inventory.unit.available");
        assertThat(rows.get("appointments.appointment.booked").path("payload").asString()).isEqualTo("{\"pointId\":\"p-1\"}");
        assertThat(rows.get("donors.consent.granted").path("payload").asString()).isEqualTo("{\"purpose\":\"CAMPAIGNS\"}");
        assertThat(rows.get("donors.consent.granted").path("aggregate_id").asString()).isEmpty();
        assertThat(rows.values()).allSatisfy(row -> assertThat(row.path("known").asBoolean()).isTrue());
    }

    @Test
    void noRowHoldsTheIdOfADonorWhateverTheEventAndWhereverTheIdTravels() {
        String correlation = correlation();
        AllowedFields allowed = AllowedFields.ofTheNetwork();
        List<String> types = new ArrayList<>(allowed.eventTypes());
        types.add("donors.donor.renamed");
        types.add("appointments.appointment.moved");

        for (String type : types) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("donorId", DONOR);
            payload.put("userId", USER);
            allowed.of(type).forEach((name, inside) -> payload.put(name, inside.isEmpty() ? "v-" + name
                    : List.of(Map.of("unitId", "u-1", "invited", 3, "donorId", DONOR, "userId", USER))));
            payload.put("hidden", Map.of("donorId", DONOR));
            publish(envelope(type, type.startsWith("donors.") ? DONOR : "agg-1", correlation, payload));
        }

        eventually(WAIT, () -> assertThat(count(correlation)).isEqualTo(types.size()));
        String everyColumn = "concat(toString(event_id), '|', event_type, '|', producer, '|', aggregate_id, '|', "
                + "correlation_id, '|', payload)";
        assertThat(clickHouse.query("SELECT count() AS n FROM events WHERE position(" + everyColumn + ", {donor:String}) > 0"
                + " OR position(" + everyColumn + ", {user:String}) > 0", Map.of("donor", DONOR, "user", USER))
                .get(0).path("n").asLong()).as("rows of the whole history with the id of the donor or of the user").isZero();
        assertThat(clickHouse.query("SELECT count() AS n FROM events FINAL WHERE correlation_id = {c:String} "
                + "AND startsWith(event_type, 'donors.') AND aggregate_id = ''", Map.of("c", correlation))
                .get(0).path("n").asLong()).as("donor events, stored without their aggregate").isEqualTo(6);
    }

    @Test
    void threeDeliveriesOfAnEventCountOne() {
        String correlation = correlation();
        Envelope event = envelope("inventory.stock.critical", "b-1:O_NEG:RBC", correlation, Map.of("available", 2));
        clickHouse.execute("SYSTEM STOP MERGES events", Map.of());
        try {
            // One by one: repeats inside one write are already dropped by ClickHouse when it writes them.
            for (int delivery = 1; delivery <= 3; delivery++) {
                int written = delivery;
                publish(event);
                eventually(WAIT, () -> assertThat(rowsOnDisk(correlation)).as("deliveries written").isEqualTo(written));
            }
            assertThat(count(correlation)).as("and they count one").isEqualTo(1);

            publish(event);
            publish(event);
            publish(envelope("inventory.stock.critical", "b-1:O_NEG:RBC", correlation, Map.of("available", 1)));
            eventually(WAIT, () -> assertThat(count(correlation)).as("two more of it and another event").isEqualTo(2));
        } finally {
            clickHouse.execute("SYSTEM START MERGES events", Map.of());
        }
    }

    @Test
    void aBatchIsFiveHundredEventsAtMost() {
        String correlation = correlation();
        eventually(WAIT, () -> assertThat(depth(QUEUE)).as("the queue is there and empty").isZero());
        reading.stop();
        try {
            for (int i = 0; i < 1200; i++) {
                publish(envelope("inventory.unit.expired", "u-" + i, correlation, Map.of("unitId", "u-" + i)));
            }
            eventually(WAIT, () -> assertThat(depth(QUEUE)).isEqualTo(1200));
        } finally {
            reading.start();
        }

        eventually(WAIT, () -> assertThat(count(correlation)).isEqualTo(1200));
        assertThat(writes(correlation)).as("events in each write to the history").containsExactly(500, 500, 200);
    }

    @Test
    void whileClickHouseIsDownNothingIsLostAndTheReaderRecoversAlone() {
        String correlation = correlation();
        eventually(WAIT, () -> assertThat(depth(QUEUE)).as("the queue is there and empty").isZero());
        int deadLetters = depth(DLQ);
        LINE.cut();
        try {
            for (int i = 0; i < 30; i++) {
                publish(envelope("inventory.unit.expired", "u-" + i, correlation, Map.of("unitId", "u-" + i)));
            }
            eventually(WAIT, () -> verify(eventStore, atLeast(3)).store(anyList()));
            assertThat(depth(DLQ)).as("a database that is down sends nothing to the dead letters").isEqualTo(deadLetters);
        } finally {
            LINE.restore();
        }

        eventually(WAIT, () -> assertThat(count(correlation)).isEqualTo(30));
        eventually(WAIT, () -> assertThat(management("/api/queues/%2F/" + QUEUE).path("messages").asInt(-1))
                .as("nothing left in the queue, acknowledged or not").isZero());
        assertThat(depth(DLQ)).isEqualTo(deadLetters);
    }

    /** The process dies after ClickHouse confirmed the batch and before the broker heard the acknowledgement. */
    @Test
    void aCrashBetweenTheStoreAndTheAcknowledgementWritesTwiceAndCountsOnce() {
        String correlation = correlation();
        AtomicBoolean crashed = new AtomicBoolean();
        doAnswer(write -> {
            Object result = write.callRealMethod();
            List<StoredEvent> batch = write.getArgument(0);
            if (batch.get(0).correlationId().equals(correlation) && crashed.compareAndSet(false, true)) {
                connectionFactory.resetConnection();
            }
            return result;
        }).when(eventStore).store(anyList());
        clickHouse.execute("SYSTEM STOP MERGES events", Map.of());
        try {
            eventually(WAIT, () -> assertThat(depth(QUEUE)).as("the queue is there and empty").isZero());
            reading.stop();
            try {
                for (int i = 0; i < 20; i++) {
                    publish(envelope("inventory.unit.expired", "u-" + i, correlation, Map.of("unitId", "u-" + i)));
                }
                eventually(WAIT, () -> assertThat(depth(QUEUE)).isEqualTo(20));
            } finally {
                reading.start();
            }

            eventually(WAIT, () -> assertThat(rowsOnDisk(correlation)).as("the batch came again and was written again")
                    .isEqualTo(40));
            assertThat(crashed).isTrue();
            assertThat(count(correlation)).as("and every event counts once").isEqualTo(20);
        } finally {
            clickHouse.execute("SYSTEM START MERGES events", Map.of());
        }
    }

    @Test
    void aPoisonedMessageInTheMiddleGoesAloneToTheDeadLetters() {
        String correlation = correlation();
        eventually(WAIT, () -> assertThat(depth(DLQ)).as("the dead letter queue is there").isGreaterThanOrEqualTo(0));
        admin.purgeQueue(DLQ, false);
        Envelope outOfTheHistory = new Envelope(UUID.randomUUID(), "inventory.unit.expired", "u-9", 1,
                Instant.parse("2500-01-01T00:00:00Z"), 1, correlation, null, null, "ms-inventory", mapper.createObjectNode());
        Envelope listAsPayload = new Envelope(UUID.randomUUID(), "inventory.unit.expired", "u-3", 1, NOW, 1, correlation,
                null, null, "ms-inventory", mapper.createArrayNode().add(1));
        reading.stop();
        try {
            publish(envelope("inventory.unit.expired", "u-1", correlation, Map.of("unitId", "u-1")));
            publish("inventory.unit.expired", "this is not JSON".getBytes(StandardCharsets.UTF_8));
            publish("donors.donor.registered", ("{\"donorId\":\"" + DONOR + "\"}").getBytes(StandardCharsets.UTF_8));
            publish(outOfTheHistory);
            publish(envelope("inventory.unit.expired", "u-2", correlation, Map.of("unitId", "u-2")));
            publish(listAsPayload);
        } finally {
            reading.start();
        }

        eventually(WAIT, () -> assertThat(count(correlation)).as("the good ones are stored").isEqualTo(3));
        eventually(WAIT, () -> assertThat(depth(DLQ)).as("the poisoned ones are put aside").isEqualTo(3));
        List<String> bodies = new ArrayList<>();
        List<Object> reasons = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Message dead = rabbit.receive(DLQ, 2000);
            assertThat(dead).as("dead letter " + i).isNotNull();
            bodies.add(new String(dead.getBody(), StandardCharsets.UTF_8));
            reasons.add(dead.getMessageProperties().getHeaders().get("x-yawar-error"));
        }
        assertThat(bodies).as("as they came").containsExactlyInAnyOrder("this is not JSON",
                "{\"donorId\":\"" + DONOR + "\"}", new String(codec.write(outOfTheHistory), StandardCharsets.UTF_8));
        assertThat(reasons).allSatisfy(reason -> assertThat(String.valueOf(reason)).isNotBlank().doesNotContain(DONOR)
                .doesNotContain("not JSON"));
        assertThat(depth(QUEUE)).isZero();
    }

    /** The broker never hands over more than one batch without an acknowledgement, however long the queue is. */
    @Test
    @Timeout(600)
    void withFiftyThousandEventsQueuedTheServiceHoldsOneBatchAtMost() {
        String correlation = correlation();
        int events = 50_000;
        eventually(WAIT, () -> assertThat(depth(QUEUE)).as("the queue is there and empty").isZero());
        reading.stop();
        try {
            for (int i = 0; i < events; i++) {
                publish(envelope("inventory.unit.expired", "u-" + i, correlation, Map.of("unitId", "u-" + i)));
            }
            eventually(Duration.ofMinutes(2), () -> assertThat(depth(QUEUE)).isEqualTo(events));
        } finally {
            reading.start();
        }

        List<Integer> notAcknowledged = new ArrayList<>();
        eventually(Duration.ofMinutes(5), () -> {
            notAcknowledged.add(management("/api/queues/%2F/" + QUEUE).path("messages_unacknowledged").asInt(0));
            assertThat(count(correlation)).isEqualTo(events);
        });
        List<Integer> writes = writes(correlation);
        System.out.printf("50000 queued: %d writes, largest %d; not acknowledged at most %d in %d samples%n", writes.size(),
                writes.stream().mapToInt(Integer::intValue).max().orElse(0),
                notAcknowledged.stream().mapToInt(Integer::intValue).max().orElse(0), notAcknowledged.size());
        assertThat(writes).as("events in each write to the history").allSatisfy(size -> assertThat(size).isBetween(1, 500));
        assertThat(writes.stream().mapToInt(Integer::intValue).sum()).isEqualTo(events);
        assertThat(notAcknowledged).as("messages the broker handed over and are not acknowledged yet")
                .allSatisfy(count -> assertThat(count).isBetween(0, 500));
        eventually(WAIT, () -> assertThat(management("/api/queues/%2F/" + QUEUE).path("messages").asInt(-1)).isZero());
    }

    private static String correlation() {
        return "corr-" + UUID.randomUUID();
    }

    private Envelope envelope(String type, String aggregateId, String correlation, Map<String, Object> payload) {
        return new Envelope(UUID.randomUUID(), type, aggregateId, 1, NOW, 1, correlation, null, null,
                "ms-" + type.substring(0, type.indexOf('.')), mapper.valueToTree(payload));
    }

    private void publish(Envelope envelope) {
        publish(envelope.eventType(), codec.write(envelope));
    }

    private void publish(String routingKey, byte[] body) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        rabbit.send("yawar.events", routingKey, new Message(body, properties));
    }

    /** Events of that correlation, as every query of the service counts them. */
    private long count(String correlation) {
        return clickHouse.query("SELECT count() AS n FROM events FINAL WHERE correlation_id = {c:String}",
                Map.of("c", correlation)).get(0).path("n").asLong();
    }

    /** Rows of that correlation as they are on disk, repeats included. */
    private long rowsOnDisk(String correlation) {
        return clickHouse.query("SELECT count() AS n FROM events WHERE correlation_id = {c:String}",
                Map.of("c", correlation)).get(0).path("n").asLong();
    }

    private List<JsonNode> rows(String correlation) {
        return clickHouse.query("SELECT * FROM events FINAL WHERE correlation_id = {c:String}", Map.of("c", correlation));
    }

    private List<String> types(String correlation) {
        return rows(correlation).stream().map(row -> row.path("event_type").asString()).toList();
    }

    /** The sizes of the writes to the history that carried events of that correlation, in order. */
    private List<Integer> writes(String correlation) {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<StoredEvent>> written = ArgumentCaptor.forClass(List.class);
        verify(eventStore, atLeastOnce()).store(written.capture());
        return written.getAllValues().stream().filter(batch -> !batch.isEmpty()
                && batch.get(0).correlationId().equals(correlation)).map(List::size).toList();
    }

    /** Messages ready in the queue, or -1 when the queue does not exist. */
    private int depth(String queue) {
        QueueInformation information = admin.getQueueInfo(queue);
        return information == null ? -1 : Math.toIntExact(information.getMessageCount());
    }

    /** What the management API of RabbitMQ says, or an empty answer when it says no. */
    private JsonNode management(String path) {
        try {
            String credentials = Base64.getEncoder().encodeToString((RABBIT.getAdminUsername() + ":"
                    + RABBIT.getAdminPassword()).getBytes(StandardCharsets.UTF_8));
            HttpResponse<String> response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                    URI.create(RABBIT.getHttpUrl() + path)).header("Authorization", "Basic " + credentials).build(),
                    HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? mapper.readTree(response.body()) : mapper.createArrayNode();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
