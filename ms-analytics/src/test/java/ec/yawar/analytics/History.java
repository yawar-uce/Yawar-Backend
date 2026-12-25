package ec.yawar.analytics;

import ec.yawar.analytics.infrastructure.clickhouse.ClickHouse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Events as the other services publish them (only the members ms-analytics keeps), written straight to the table
 * {@code events} in the order given: the n-th event is stored one millisecond after the one before, as if they had
 * arrived one by one.
 */
public final class History {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** One event of the history. */
    public record Event(String type, String aggregateId, long version, Instant occurredAt, Map<String, Object> payload) {
    }

    private History() {
    }

    /**
     * Empties the history, the fictitious demand, the models, the runs and what waits to be published: every test
     * starts from nothing.
     */
    public static void clear(ClickHouse clickHouse) {
        clickHouse.execute("TRUNCATE TABLE events", Map.of());
        clickHouse.execute("TRUNCATE TABLE demo_demand", Map.of());
        for (String table : List.of("model_versions", "forecasts", "training_runs", "publications")) {
            clickHouse.execute("TRUNCATE TABLE " + table, Map.of());
        }
    }

    public static void write(ClickHouse clickHouse, Instant firstStoredAt, List<Event> events) {
        List<ObjectNode> rows = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) {
            Event event = events.get(i);
            ObjectNode row = JSON.createObjectNode();
            row.put("event_id", UUID.randomUUID().toString());
            row.put("event_type", event.type());
            row.put("producer", "ms-" + event.type().substring(0, event.type().indexOf('.')));
            row.put("aggregate_id", event.aggregateId());
            row.put("aggregate_version", event.version());
            row.put("occurred_at", event.occurredAt().toString());
            row.put("schema_version", 1);
            row.put("correlation_id", "history");
            row.put("known", true);
            row.put("payload", JSON.writeValueAsString(event.payload()));
            row.put("stored_at", firstStoredAt.plusMillis(i).toString());
            rows.add(row);
        }
        // An INSERT of many rows is cut in pieces so that no request is too large.
        for (int from = 0; from < rows.size(); from += 2000) {
            clickHouse.insert("events", rows.subList(from, Math.min(rows.size(), from + 2000)));
        }
    }

    public static void write(ClickHouse clickHouse, Instant firstStoredAt, Event... events) {
        write(clickHouse, firstStoredAt, List.of(events));
    }

    // --- units of ms-inventory -------------------------------------------------------------------------------------

    public static Event registered(String unit, long version, Instant at, String bank, Instant expires) {
        return new Event("inventory.unit.registered", unit, version, at, members("unitId", unit, "bankId", bank,
                "component", "WHOLE_BLOOD", "collectedAt", at.toString(), "expiresAt", expires.toString(),
                "status", "QUARANTINE"));
    }

    public static Event available(String unit, long version, Instant at, String bank, String bloodType,
            String component, Instant expires) {
        return new Event("inventory.unit.available", unit, version, at, members("unitId", unit, "bankId", bank,
                "bloodType", bloodType, "component", component, "expiresAt", expires.toString()));
    }

    public static Event blocked(String unit, long version, Instant at, String bank, String bloodType,
            String component, String reservation) {
        return new Event("inventory.unit.blocked", unit, version, at, members("unitId", unit, "bankId", bank,
                "bloodType", bloodType, "component", component, "cause", "MANUAL", "reservationId", reservation));
    }

    public static Event discarded(String unit, long version, Instant at, String bank, String bloodType,
            String component, String reservation) {
        return new Event("inventory.unit.discarded", unit, version, at, members("unitId", unit, "bankId", bank,
                "bloodType", bloodType, "component", component, "reason", "DAMAGED", "reservationId", reservation));
    }

    public static Event expired(String unit, long version, Instant at, String bank, String bloodType,
            String component, Instant expires) {
        return new Event("inventory.unit.expired", unit, version, at, members("unitId", unit, "bankId", bank,
                "bloodType", bloodType, "component", component, "expiresAt", expires.toString()));
    }

    // --- reservations of ms-inventory: the version is the one of the reservation ------------------------------------

    /** Every unit of the reservation is of that bank and expires at that moment. */
    public static Event reserved(String reservation, long version, Instant at, String bloodType, String component,
            String bank, Instant expires, String... units) {
        List<Map<String, Object>> held = new ArrayList<>();
        for (String unit : units) {
            held.add(members("unitId", unit, "bankId", bank, "expiresAt", expires.toString()));
        }
        return new Event("inventory.units.reserved", reservation, version, at, members("reservationId", reservation,
                "requestId", "request-of-" + reservation, "bloodType", bloodType, "component", component,
                "quantity", units.length, "units", held));
    }

    public static Event released(String reservation, long version, Instant at, String... units) {
        return ofReservation("inventory.reservation.released", reservation, version, at, units);
    }

    public static Event dispatched(String reservation, long version, Instant at, String... units) {
        return ofReservation("inventory.dispatch.confirmed", reservation, version, at, units);
    }

    public static Event delivered(String reservation, long version, Instant at, String... units) {
        return ofReservation("inventory.units.delivered", reservation, version, at, units);
    }

    private static Event ofReservation(String type, String reservation, long version, Instant at, String... units) {
        return new Event(type, reservation, version, at, members("reservationId", reservation,
                "requestId", "request-of-" + reservation, "unitIds", List.of(units)));
    }

    // --- the other services ----------------------------------------------------------------------------------------

    public static Event donation(String donation, Instant at, String point) {
        return new Event("appointments.donation.recorded", "appointment-of-" + donation, 3, at,
                members("donationId", donation, "pointId", point, "donatedAt", at.toString()));
    }

    public static Event requestCreated(String request, Instant at, String bloodType, String component, int quantity) {
        return new Event("distribution.request.created", request, 1, at, request(request, bloodType, component,
                quantity));
    }

    public static Event requestDelivered(String request, Instant at, String bloodType, String component,
            int quantity) {
        return new Event("distribution.request.delivered", request, 4, at, request(request, bloodType, component,
                quantity));
    }

    private static Map<String, Object> request(String request, String bloodType, String component, int quantity) {
        return members("requestId", request, "hospitalCode", "H-01", "bloodType", bloodType, "component", component,
                "quantity", quantity, "priority", "NORMAL");
    }

    public static Event stockCritical(String bank, Instant at, String bloodType, String component) {
        return new Event("inventory.stock.critical", bank + ":" + bloodType + ":" + component, 1, at,
                members("bankId", bank, "bloodType", bloodType, "component", component, "available", 1, "minimum", 5));
    }

    /** {@code demo} null is a fridge that does not say it: a real one. */
    public static Event excursion(String excursion, Instant at, Boolean demo) {
        return new Event("coldchain.excursion.detected", excursion, 2, at,
                members("demo", demo, "excursionId", excursion, "fridgeId", "fridge-1", "temperature", 9.5));
    }

    public static Event campaignLaunched(String campaign, Instant at, boolean demo) {
        return new Event("campaigns.campaign.launched", campaign, 2, at,
                members("campaignId", campaign, "origin", "MANUAL", "demo", demo, "bloodType", "O_NEG"));
    }

    /** A total that is null was published as "fewer than 5". */
    public static Event campaignClosed(String campaign, Instant at, boolean demo, Integer invited,
            Integer appointments, Integer donations) {
        return new Event("campaigns.campaign.closed", campaign, 3, at, members("campaignId", campaign,
                "origin", "MANUAL", "demo", demo, "bloodType", "O_NEG", "closeReason", "EXPIRED",
                "totals", members("invited", total(invited), "appointments", total(appointments),
                        "donations", total(donations))));
    }

    private static Map<String, Object> total(Integer value) {
        Map<String, Object> total = new LinkedHashMap<>();
        total.put("value", value);
        total.put("masked", value == null);
        return total;
    }

    /** A payload from names and values; a null value leaves the member out. */
    public static Map<String, Object> members(Object... namesAndValues) {
        Map<String, Object> members = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            if (namesAndValues[i + 1] != null) {
                members.put((String) namesAndValues[i], namesAndValues[i + 1]);
            }
        }
        return members;
    }
}
