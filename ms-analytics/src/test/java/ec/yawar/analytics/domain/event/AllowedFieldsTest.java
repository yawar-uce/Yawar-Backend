package ec.yawar.analytics.domain.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class AllowedFieldsTest {

    private static final String DONOR = "5b0c2a0e-9d0f-4d5e-8a55-0d7f3c1e9a11";
    private static final String USER = "f1a6c7d2-33b4-4f0e-9c7a-6a2b8d4e5f60";
    private static final Instant AT = Instant.parse("2090-03-04T15:00:00Z");

    /** The services whose events are history, and the prefix each one publishes under. */
    private static final Map<String, String> PUBLISHERS = Map.of("ms-donors", "donors.", "ms-appointments",
            "appointments.", "ms-inventory", "inventory.", "ms-cold-chain", "coldchain.", "ms-distribution",
            "distribution.", "ms-notifications", "notifications.", "ms-campaigns", "campaigns.");

    private final AllowedFields allowed = AllowedFields.ofTheNetwork();

    @Test
    void everyEventOfTheContractsHasAListAndNoListIsForAnEventThatDoesNotExist() throws IOException {
        assertThat(new TreeSet<>(allowed.eventTypes())).isEqualTo(new TreeSet<>(contract().keySet()));
    }

    @Test
    void aListOnlyNamesMembersTheContractOfItsEventHas() throws IOException {
        Map<String, Map<String, Set<String>>> contract = contract();
        assertThat(allowed.eventTypes()).isNotEmpty();
        for (String type : allowed.eventTypes()) {
            Map<String, Set<String>> members = contract.get(type);
            assertThat(members).as(type).isNotNull();
            assertThat(members.keySet()).as(type).containsAll(allowed.of(type).keySet());
            allowed.of(type).forEach((name, inside) ->
                    assertThat(members.get(name)).as(type + "." + name).containsAll(inside));
        }
    }

    /** A member that the contract describes as an object cannot be listed as if it were a number: it would be dropped. */
    @Test
    void everyListedMemberIsAPlainMemberOfTheContractHoweverDeepItIs() throws IOException {
        Map<String, Set<String>> contract = contractPaths();
        assertThat(allowed.eventTypes()).isNotEmpty();
        for (String type : allowed.eventTypes()) {
            assertThat(contract.get(type)).as(type).isNotNull().containsAll(allowed.paths(type));
        }
    }

    @Test
    void theTotalsOfAClosedCampaignKeepTheirNumberAndWhetherTheyAreMasked() {
        Map<String, Object> donations = new LinkedHashMap<>();
        donations.put("value", null);
        donations.put("masked", true);
        donations.put("donorId", DONOR);
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("invited", Map.of("value", 100, "masked", false));
        totals.put("appointments", Map.of("value", 12, "masked", false, "names", List.of("someone")));
        totals.put("donations", donations);
        totals.put("notSent", Map.of("value", 3, "masked", true));

        StoredEvent closed = allowed.keep(event("campaigns.campaign.closed", "c-1", Map.of("totals", totals)));

        Map<String, Object> keptDonations = new LinkedHashMap<>();
        keptDonations.put("value", null);
        keptDonations.put("masked", true);
        assertThat(closed.payload()).containsOnlyKeys("totals");
        assertThat(closed.payload().get("totals")).isEqualTo(Map.of("invited", Map.of("value", 100, "masked", false),
                "appointments", Map.of("value", 12, "masked", false), "donations", keptDonations));
        assertThat(closed.toString()).doesNotContain(DONOR).doesNotContain("someone");
    }

    @Test
    void noListNamesAPersonAFreeTextOrTheWayFromAUnitToAnAppointment() {
        assertThat(allowed.eventTypes()).isNotEmpty();
        for (String type : allowed.eventTypes()) {
            Set<String> names = new TreeSet<>(allowed.of(type).keySet());
            allowed.of(type).values().forEach(names::addAll);
            assertThat(names).as(type).doesNotContain("donorId", "userId", "label", "pointName", "pointAddress",
                    "subject", "body");
        }
        assertThat(allowed.of("inventory.unit.registered")).doesNotContainKey("donationId");
        assertThat(allowed.of("inventory.unit.available")).doesNotContainKey("donationId");
        assertThat(allowed.of("appointments.donation.recorded")).doesNotContainKey("appointmentId");
    }

    @Test
    void ofAKnownEventOnlyTheListedMembersAreKept() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("appointmentId", "a-1");
        payload.put("donorId", DONOR);
        payload.put("slotId", "s-1");
        payload.put("pointId", "p-1");
        payload.put("date", "2090-03-10");
        payload.put("startsAt", "2090-03-10T14:00:00Z");
        payload.put("pointName", "Cruz Roja Quito");
        payload.put("pointAddress", "Av. Colombia");
        payload.put("somethingNew", "added by the producer tomorrow");

        StoredEvent stored = allowed.keep(event("appointments.appointment.booked", "a-1", payload));

        assertThat(stored.known()).isTrue();
        assertThat(stored.payload()).containsOnlyKeys("appointmentId", "slotId", "pointId", "date", "startsAt")
                .containsEntry("startsAt", "2090-03-10T14:00:00Z");
        assertThat(stored.aggregateId()).isEqualTo("a-1");
    }

    @Test
    void theEnvelopeIsKeptAsItCame() {
        IncomingEvent event = event("inventory.stock.critical", "bank:O_NEG:RBC", Map.of("available", 2));

        StoredEvent stored = allowed.keep(event);

        assertThat(stored.eventId()).isEqualTo(event.eventId());
        assertThat(stored.eventType()).isEqualTo("inventory.stock.critical");
        assertThat(stored.producer()).isEqualTo("ms-test");
        assertThat(stored.aggregateId()).isEqualTo("bank:O_NEG:RBC");
        assertThat(stored.aggregateVersion()).isEqualTo(7);
        assertThat(stored.occurredAt()).isEqualTo(AT);
        assertThat(stored.schemaVersion()).isEqualTo(1);
        assertThat(stored.correlationId()).isEqualTo("corr-1");
        assertThat(stored.payload()).containsExactly(Map.entry("available", 2));
    }

    @Test
    void anEventOfAnUnknownTypeIsKeptWithItsEnvelopeOnly() {
        StoredEvent stored = allowed.keep(event("inventory.unit.teleported", "u-1", Map.of("unitId", "u-1", "to", "x")));

        assertThat(stored.known()).isFalse();
        assertThat(stored.payload()).isEmpty();
        assertThat(stored.aggregateId()).isEqualTo("u-1");
        assertThat(stored.eventType()).isEqualTo("inventory.unit.teleported");
    }

    @Test
    void theAggregateOfADonorEventIsAPersonAndIsNotKept() {
        StoredEvent known = allowed.keep(event("donors.consent.granted", DONOR,
                Map.of("donorId", DONOR, "purpose", "CAMPAIGNS", "policyVersion", "1", "grantedAt", "2090-03-04T15:00:00Z")));
        StoredEvent unknown = allowed.keep(event("donors.donor.renamed", DONOR, Map.of("donorId", DONOR)));

        assertThat(known.aggregateId()).isEmpty();
        assertThat(known.payload()).containsOnlyKeys("purpose", "policyVersion", "grantedAt");
        assertThat(unknown.aggregateId()).isEmpty();
        assertThat(unknown.known()).isFalse();
        assertThat(known.toString() + unknown).doesNotContain(DONOR);
    }

    @Test
    void theIdOfAPersonIsInNoStoredEventWhereverItTravels() {
        assertThat(allowed.eventTypes()).isNotEmpty();
        for (String type : allowed.eventTypes()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("donorId", DONOR);
            payload.put("userId", USER);
            for (String name : allowed.of(type).keySet()) {
                // A producer that hides a person inside a member that is allowed.
                payload.put(name, Map.of("donorId", DONOR, "userId", USER, "unitId", "u-1", "invited", 3));
            }
            StoredEvent inObjects = allowed.keep(event(type, "x-1", payload));
            for (String name : allowed.of(type).keySet()) {
                payload.put(name, List.of(Map.of("donorId", DONOR, "userId", USER), "plain"));
            }
            StoredEvent inLists = allowed.keep(event(type, "x-1", payload));

            assertThat(inObjects.toString() + inLists).as(type).doesNotContain(DONOR).doesNotContain(USER);
        }
    }

    @Test
    void aPlainMemberKeepsScalarsAndListsOfScalarsButNeverAnObject() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reservationId", "r-1");
        payload.put("requestId", Map.of("hidden", "object"));
        payload.put("reason", null);
        payload.put("unitIds", List.of("u-1", Map.of("hidden", "object"), "u-2", List.of("nested")));

        StoredEvent stored = allowed.keep(event("inventory.reservation.released", "r-1", payload));

        assertThat(stored.payload()).containsOnlyKeys("reservationId", "reason", "unitIds")
                .containsEntry("reason", null).containsEntry("unitIds", List.of("u-1", "u-2"));
    }

    @Test
    void ofAnObjectOrAListOfObjectsOnlyTheMembersListedInsideAreKept() {
        Map<String, Object> unit = new LinkedHashMap<>();
        unit.put("unitId", "u-1");
        unit.put("bankId", "b-1");
        unit.put("expiresAt", "2090-04-01T00:00:00Z");
        unit.put("fridgeId", null);
        unit.put("donationId", "d-1");
        unit.put("position", Map.of("shelf", 2));
        Map<String, Object> reserved = new LinkedHashMap<>();
        reserved.put("reservationId", "r-1");
        reserved.put("quantity", 1);
        reserved.put("units", List.of(unit, "not an object"));

        StoredEvent units = allowed.keep(event("inventory.units.reserved", "r-1", reserved));
        StoredEvent wrong = allowed.keep(event("campaigns.campaign.closed", "c-1", Map.of("totals", "ten")));
        StoredEvent plainNumbers = allowed.keep(event("campaigns.campaign.closed", "c-1",
                Map.of("totals", Map.of("invited", 10, "appointments", 4, "donations", 3))));

        Map<String, Object> keptUnit = new LinkedHashMap<>();
        keptUnit.put("unitId", "u-1");
        keptUnit.put("bankId", "b-1");
        keptUnit.put("expiresAt", "2090-04-01T00:00:00Z");
        keptUnit.put("fridgeId", null);
        assertThat(units.payload()).containsOnlyKeys("reservationId", "quantity", "units")
                .containsEntry("units", List.of(keptUnit));
        assertThat(plainNumbers.payload()).as("a number where the contract has an object is not kept")
                .containsExactly(Map.entry("totals", Map.of()));
        assertThat(wrong.known()).isTrue();
        assertThat(wrong.payload()).isEmpty();
    }

    @Test
    void aKnownEventWithoutPayloadMembersIsKeptEmpty() {
        StoredEvent stored = allowed.keep(event("donors.profile.completed", DONOR, Map.of()));

        assertThat(stored.known()).isTrue();
        assertThat(stored.payload()).isEmpty();
    }

    private static IncomingEvent event(String type, String aggregateId, Map<String, Object> payload) {
        return new IncomingEvent(UUID.randomUUID(), type, "ms-test", aggregateId, 7, AT, 1, "corr-1", payload);
    }

    /**
     * Every event the seven services publish, from their AsyncAPI files: type, members of the payload and, for a member
     * that is an object or a list of objects, the members inside it.
     */
    private static Map<String, Map<String, Set<String>>> contract() throws IOException {
        Map<String, Map<String, Set<String>>> events = new TreeMap<>();
        for (Map.Entry<String, String> publisher : PUBLISHERS.entrySet()) {
            Path file = Path.of("..", "docs", "asyncapi", publisher.getKey() + ".yaml");
            Map<String, Object> document;
            try (Reader reader = Files.newBufferedReader(file)) {
                document = new Yaml().load(reader);
            }
            for (Object operation : object(document.get("operations")).values()) {
                Map<String, Object> channel = resolved(document, object(operation).get("channel"));
                String address = String.valueOf(channel.get("address"));
                if (!"send".equals(object(operation).get("action")) || !address.startsWith(publisher.getValue())) {
                    continue;
                }
                for (Object message : object(channel.get("messages")).values()) {
                    Map<String, Object> envelope = resolved(document, resolved(document, message).get("payload"));
                    Map<String, Object> payload = resolved(document, properties(document, envelope).get("payload"));
                    Map<String, Set<String>> members = new TreeMap<>();
                    properties(document, payload).forEach((name, schema) -> {
                        Map<String, Object> member = resolved(document, schema);
                        if (member.get("items") != null) {
                            member = resolved(document, member.get("items"));
                        }
                        members.put(name, properties(document, member).keySet());
                    });
                    events.put(address, members);
                }
            }
        }
        return events;
    }

    /** Every plain member of the payload of every event of the contracts, as a path with dots. */
    private static Map<String, Set<String>> contractPaths() throws IOException {
        Map<String, Set<String>> events = new TreeMap<>();
        for (Map.Entry<String, String> publisher : PUBLISHERS.entrySet()) {
            Path file = Path.of("..", "docs", "asyncapi", publisher.getKey() + ".yaml");
            Map<String, Object> document;
            try (Reader reader = Files.newBufferedReader(file)) {
                document = new Yaml().load(reader);
            }
            for (Object operation : object(document.get("operations")).values()) {
                Map<String, Object> channel = resolved(document, object(operation).get("channel"));
                String address = String.valueOf(channel.get("address"));
                if (!"send".equals(object(operation).get("action")) || !address.startsWith(publisher.getValue())) {
                    continue;
                }
                for (Object message : object(channel.get("messages")).values()) {
                    Map<String, Object> envelope = resolved(document, resolved(document, message).get("payload"));
                    Set<String> paths = new TreeSet<>();
                    plain(document, resolved(document, properties(document, envelope).get("payload")), "", paths);
                    events.put(address, paths);
                }
            }
        }
        return events;
    }

    /** Adds the members of the schema that are not objects; of those that are (or are lists of them), what is inside. */
    private static void plain(Map<String, Object> document, Map<String, Object> schema, String prefix, Set<String> paths) {
        properties(document, schema).forEach((name, described) -> {
            Map<String, Object> member = resolved(document, described);
            if (member.get("items") != null) {
                member = resolved(document, member.get("items"));
            }
            if (properties(document, member).isEmpty()) {
                paths.add(prefix + name);
            } else {
                plain(document, member, prefix + name + ".", paths);
            }
        });
    }

    /** The properties of a schema, with those of its {@code allOf} parts. */
    private static Map<String, Object> properties(Map<String, Object> document, Map<String, Object> schema) {
        Map<String, Object> all = new LinkedHashMap<>(object(schema.get("properties")));
        List<Object> parts = schema.get("allOf") instanceof List<?> list ? new ArrayList<>(list) : List.of();
        for (Object part : parts) {
            all.putAll(properties(document, resolved(document, part)));
        }
        return all;
    }

    private static Map<String, Object> resolved(Map<String, Object> document, Object node) {
        Map<String, Object> current = object(node);
        while (current.get("$ref") instanceof String reference) {
            Object target = document;
            for (String part : reference.substring(2).split("/")) {
                target = object(target).get(part.replace("~1", "/").replace("~0", "~"));
            }
            current = object(target);
        }
        return current;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object node) {
        return node instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }
}
