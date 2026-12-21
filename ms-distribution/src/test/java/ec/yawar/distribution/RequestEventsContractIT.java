package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.distribution.application.StaleRequestVersionException;
import ec.yawar.distribution.domain.BloodType;
import ec.yawar.distribution.domain.Component;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.UnitsOrder;
import ec.yawar.platform.envelope.Envelope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The events of ms-distribution as another service gets them: out of the outbox, through RabbitMQ, and each one checked
 * against {@code docs/asyncapi/ms-distribution.yaml} (V-02).
 */
class RequestEventsContractIT extends AbstractDistributionIT {

    private static final String SUBSCRIBER = "it.request-events";
    private static final Path ASYNCAPI = Path.of("..", "docs", "asyncapi", "ms-distribution.yaml");
    private static final ObjectMapper YAML = YAMLMapper.builder().build();

    private static JsonNode contract;

    @Autowired AmqpAdmin admin;

    @BeforeAll
    static void readTheContract() throws Exception {
        contract = YAML.readTree(Files.readString(ASYNCAPI));
    }

    @BeforeEach
    void subscribe() {
        admin.declareQueue(QueueBuilder.durable(SUBSCRIBER).build());
        admin.declareBinding(new Binding(SUBSCRIBER, Binding.DestinationType.QUEUE, EVENTS, "distribution.#", null));
    }

    @AfterEach
    void unsubscribe() {
        admin.deleteQueue(SUBSCRIBER);
    }

    // --- scenarios ----------------------------------------------------------------------------------------------

    @Test
    void theAsyncApiListsExactlyTheSevenEvents() {
        Set<String> sent = new TreeSet<>();
        for (JsonNode operation : contract.path("operations")) {
            JsonNode channel = resolve(operation.path("channel"));
            if ("send".equals(operation.path("action").asString())
                    && EVENTS.equals(channel.at("/bindings/amqp/exchange/name").asString())) {
                sent.add(channel.path("address").asString());
            }
        }
        assertThat(sent).containsExactlyInAnyOrder("distribution.request.created", "distribution.request.reserved",
                "distribution.request.dispatched", "distribution.request.delivered", "distribution.request.rejected",
                "distribution.request.cancelled", "distribution.request.failed");
    }

    @Test
    void aRequestThatIsDeliveredTellsEveryStep() {
        UUID request = create("quito-hcam", Priority.URGENT);
        Envelope created = next("distribution.request.created", request, 0);
        assertThat(created.payload().path("hospitalCode").asString()).isEqualTo("quito-hcam");
        assertThat(created.payload().path("priority").asString()).isEqualTo("URGENT");
        assertThat(created.payload().path("quantity").asInt()).isEqualTo(2);

        UUID reservation = askReservation(request);
        Envelope units = unitsReserved(request, reservation, 2);
        deliver(units);
        Envelope reserved = next("distribution.request.reserved", request, version(request));
        List<String> unitIds = new ArrayList<>();
        units.payload().path("units").forEach(unit -> unitIds.add(unit.path("unitId").asString()));
        assertThat(texts(reserved.payload().path("unitIds"))).isEqualTo(unitIds);
        assertThat(reserved.payload().path("reservationId").asString()).isEqualTo(reservation.toString());
        assertThat(Instant.parse(reserved.payload().path("reservedUntil").asString()))
                .isEqualTo(NOW.plus(Duration.ofMinutes(30)));

        requests.dispatch(request, version(request));
        deliver(unitsEvent("inventory.dispatch.confirmed", request, reservation));
        assertThat(texts(next("distribution.request.dispatched", request, version(request)).payload()
                .path("unitIds"))).isEqualTo(unitIds);

        requests.deliver(request, version(request));
        deliver(unitsEvent("inventory.units.delivered", request, reservation));
        assertThat(texts(next("distribution.request.delivered", request, version(request)).payload()
                .path("unitIds"))).isEqualTo(unitIds);
        assertNothingElse();
    }

    @Test
    void aRequestWithoutStockSaysWhyItIsRejected() {
        UUID request = create("quito-hcam", Priority.URGENT);
        next("distribution.request.created", request, 0);

        deliver(reservationRejected(request, askReservation(request)));
        assertReason(next("distribution.request.rejected", request, version(request)), "INSUFFICIENT_STOCK");
    }

    @Test
    void aRequestCancelledBeforeItsTurnHasNoReservation() {
        UUID request = create("quito-hcam", Priority.URGENT);
        next("distribution.request.created", request, 0);

        requests.cancel(request, new HospitalCode("quito-hcam"), 0);
        Envelope cancelled = next("distribution.request.cancelled", request, 1);
        assertReason(cancelled, "CANCELLED_BY_HOSPITAL");
        assertThat(cancelled.payload().path("reservationId").isNull()).isTrue();
    }

    @Test
    void goingBackToWaitIsNotAnEventAndFailingIs() {
        UUID request = create("quito-hcam", Priority.URGENT);
        next("distribution.request.created", request, 0);
        for (int attempt = 1; attempt <= 2; attempt++) {   // max-attempts is 2 in the profile "it"
            UUID reservation = askReservation(request);
            deliver(unitsReserved(request, reservation, 2));
            next("distribution.request.reserved", request, version(request));
            deliver(unitBlocked(reservation));
        }

        assertReason(next("distribution.request.failed", request, version(request)), "UNIT_BLOCKED");
        assertNothingElse();
    }

    @Test
    void everyRenewalHasItsOwnReservationAndTheLastOneSaysThatItWasAbandoned() {
        UUID request = create("quito-hcam", Priority.URGENT);
        next("distribution.request.created", request, 0);
        Set<String> reservations = new TreeSet<>();
        for (int expiry = 1; expiry <= 4; expiry++) {   // max-expiries is 4 by default
            UUID reservation = askReservation(request);
            deliver(unitsReserved(request, reservation, 2));
            Envelope reserved = next("distribution.request.reserved", request, version(request));
            assertThat(reservations.add(reserved.payload().path("reservationId").asString()))
                    .as("consumers deduplicate by (requestId, reservationId)").isTrue();
            deliver(reservationReleased(request, reservation, "EXPIRED"));
        }

        Envelope failed = next("distribution.request.failed", request, version(request));
        assertReason(failed, "RESERVATION_ABANDONED");
        assertThat(reservations).contains(failed.payload().path("reservationId").asString());
        assertNothingElse();
    }

    @Test
    void whatChangesNothingPublishesNothing() {
        UnitsOrder order = new UnitsOrder(BloodType.O_NEG, Component.RBC, 1, Priority.ROUTINE);
        HospitalCode hospital = new HospitalCode("quito-hcam");
        UUID request = requests.create(order, hospital, "key-12345678").id();
        requests.create(order, hospital, "key-12345678");
        try {
            requests.cancel(request, hospital, 7);
        } catch (StaleRequestVersionException expected) {
            // the transaction was rolled back
        }

        next("distribution.request.created", request, 0);
        assertNothingElse();
    }

    // --- the subscriber -----------------------------------------------------------------------------------------

    /**
     * The next event must be that one, about that request, and follow the contract. A test reads each event before it
     * causes the next one: the order of arrival of two pending events is not guaranteed.
     */
    private Envelope next(String type, UUID request, long version) {
        Message message = rabbit.receive(SUBSCRIBER, PATIENCE.toMillis());
        assertThat(message).as("%s arrives", type).isNotNull();
        Envelope event = codec.read(message.getBody());
        assertThat(event.eventType()).isEqualTo(type).isEqualTo(message.getMessageProperties().getReceivedRoutingKey());
        assertThat(event.aggregateId()).isEqualTo(request.toString());
        assertThat(event.aggregateVersion()).isEqualTo(version);
        assertThat(event.payload().path("requestId").asString()).isEqualTo(request.toString());
        assertFollowsTheContract(event);
        return event;
    }

    private void assertNothingElse() {
        await().atMost(PATIENCE).until(() -> jdbc.sql("SELECT event_type FROM outbox WHERE exchange = ? "
                + "AND published_at IS NULL").param(EVENTS).query(String.class).list().isEmpty());
        Message extra = rabbit.receive(SUBSCRIBER, 500);
        assertThat(extra == null ? null : codec.read(extra.getBody()).eventType()).isNull();
    }

    private static void assertReason(Envelope event, String reason) {
        assertThat(event.payload().path("reason").asString()).isEqualTo(reason);
    }

    private static Envelope unitBlocked(UUID reservation) {
        ObjectNode payload = JSON.createObjectNode().put("unitId", UUID.randomUUID().toString())
                .put("bankId", UUID.randomUUID().toString()).put("component", "RBC").put("cause", "MANUAL")
                .put("reservationId", reservation.toString());
        return envelope("inventory.unit.blocked", payload.path("unitId").asString(), payload);
    }

    // --- the contract -------------------------------------------------------------------------------------------

    private static void assertFollowsTheContract(Envelope event) {
        JsonNode channel = null;
        for (JsonNode candidate : contract.path("channels")) {
            if (event.eventType().equals(candidate.path("address").asString())) {
                channel = candidate;
            }
        }
        assertThat(channel).as("channel of %s", event.eventType()).isNotNull();
        JsonNode message = resolve(channel.path("messages").iterator().next());
        JsonNode members = message.at("/payload/allOf/1/properties");
        assertThat(members.at("/eventType/const").asString()).isEqualTo(event.eventType());
        assertThat(members.at("/producer/const").asString()).isEqualTo(event.producer());
        assertValid(event.eventType(), members.path("payload"), event.payload());
    }

    /** The part of JSON Schema that the contract uses; a member the schema does not list is an error. */
    private static void assertValid(String path, JsonNode declared, JsonNode value) {
        JsonNode schema = resolve(declared);
        List<String> types = schema.path("type").isArray()
                ? texts(schema.path("type")) : List.of(schema.path("type").asString());
        if (value.isNull()) {
            assertThat(types).as(path).contains("null");
            return;
        }
        if (schema.has("enum")) {
            assertThat(texts(schema.path("enum"))).as(path).contains(value.asString());
        }
        if (value.isObject()) {
            assertThat(types).as(path).contains("object");
            assertThat(schema.path("properties").propertyNames()).as("members of %s", path)
                    .containsAll(value.propertyNames());
            assertThat(value.propertyNames()).as("required members of %s", path)
                    .containsAll(texts(schema.path("required")));
            for (String name : value.propertyNames()) {
                assertValid(path + "." + name, schema.path("properties").path(name), value.path(name));
            }
        } else if (value.isArray()) {
            assertThat(types).as(path).contains("array");
            value.forEach(item -> assertValid(path + "[]", schema.path("items"), item));
        } else if (value.isIntegralNumber()) {
            assertThat(types).as(path).contains("integer");
        } else {
            assertThat(types).as(path).contains("string");
            switch (schema.path("format").asString("")) {
                case "uuid" -> UUID.fromString(value.asString());
                case "date-time" -> Instant.parse(value.asString());
                default -> { }
            }
        }
    }

    private static JsonNode resolve(JsonNode node) {
        JsonNode resolved = node;
        while (resolved.has("$ref")) {
            resolved = contract.at(resolved.path("$ref").asString().substring(1));
        }
        assertThat(resolved.isMissingNode()).as("reference %s", node).isFalse();
        return resolved;
    }

    private static List<String> texts(JsonNode array) {
        List<String> texts = new ArrayList<>();
        array.forEach(item -> texts.add(item.asString("null")));
        return texts;
    }
}
