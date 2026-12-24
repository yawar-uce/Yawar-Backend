package ec.yawar.traceability.domain.chain;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One row of the ledger, read to build a chain. The ledger keeps whatever arrives, so reading is tolerant: a member
 * that is missing or has another shape is null (or empty), never an error.
 */
public record ChainEvent(long position, UUID eventId, String eventType, String aggregateId, long aggregateVersion,
        Instant occurredAt, String producer, Map<String, Object> payload) {

    static final String DONATION_RECORDED = "appointments.donation.recorded";
    static final String UNIT_REGISTERED = "inventory.unit.registered";
    static final String UNIT_AVAILABLE = "inventory.unit.available";
    static final String UNIT_BLOCKED = "inventory.unit.blocked";
    static final String UNIT_DISCARDED = "inventory.unit.discarded";
    static final String UNIT_EXPIRED = "inventory.unit.expired";
    static final String UNITS_RESERVED = "inventory.units.reserved";
    static final String RESERVATION_RELEASED = "inventory.reservation.released";
    static final String DISPATCH_CONFIRMED = "inventory.dispatch.confirmed";
    static final String UNITS_DELIVERED = "inventory.units.delivered";

    private static final Set<String> UNIT_TYPES = Set.of(UNIT_REGISTERED, UNIT_AVAILABLE, UNIT_BLOCKED, UNIT_DISCARDED,
            UNIT_EXPIRED);
    private static final Set<String> RESERVATION_TYPES = Set.of(UNITS_RESERVED, RESERVATION_RELEASED,
            DISPATCH_CONFIRMED, UNITS_DELIVERED);

    /** What the event is about; empty for a type that is no part of a chain. */
    public Set<Ref> refs() {
        Set<Ref> refs = new LinkedHashSet<>();
        if (is(DONATION_RECORDED)) {
            add(refs, Ref.Kind.DONATION, "donationId");
        } else if (isOfUnit()) {
            add(refs, Ref.Kind.UNIT, "unitId");
        } else if (isOfReservation()) {
            add(refs, Ref.Kind.RESERVATION, "reservationId");
            units().forEach(unit -> refs.add(new Ref(Ref.Kind.UNIT, unit)));
        } else if (isOfRequest()) {
            add(refs, Ref.Kind.REQUEST, "requestId");
            units().forEach(unit -> refs.add(new Ref(Ref.Kind.UNIT, unit)));
        } else if (isOfExcursion()) {
            add(refs, Ref.Kind.EXCURSION, "excursionId");
            add(refs, Ref.Kind.FRIDGE, "fridgeId");
        }
        return refs;
    }

    private void add(Set<Ref> refs, Ref.Kind kind, String member) {
        UUID id = uuid(member);
        if (id != null) {
            refs.add(new Ref(kind, id));
        }
    }

    boolean is(String type) {
        return eventType.equals(type);
    }

    boolean isOfUnit() {
        return UNIT_TYPES.contains(eventType);
    }

    boolean isOfReservation() {
        return RESERVATION_TYPES.contains(eventType);
    }

    boolean isOfRequest() {
        return eventType.startsWith("distribution.request.");
    }

    boolean isOfExcursion() {
        return eventType.startsWith("coldchain.excursion.");
    }

    /** Every unit the event names: {@code unitId}, {@code unitIds} and {@code units[].unitId}. */
    Set<UUID> units() {
        Set<UUID> units = new LinkedHashSet<>();
        units.add(uuid("unitId"));
        if (payload.get("unitIds") instanceof List<?> ids) {
            ids.forEach(id -> units.add(toUuid(id)));
        }
        if (payload.get("units") instanceof List<?> items) {
            items.stream().filter(Map.class::isInstance).forEach(item -> units.add(toUuid(((Map<?, ?>) item).get("unitId"))));
        }
        units.removeIf(Objects::isNull);
        return units;
    }

    UUID uuid(String member) {
        return toUuid(payload.get(member));
    }

    String text(String member) {
        return payload.get(member) instanceof String value ? value : null;
    }

    Boolean bool(String member) {
        return payload.get(member) instanceof Boolean value ? value : null;
    }

    BigDecimal number(String member) {
        return payload.get(member) instanceof Number value ? new BigDecimal(value.toString()) : null;
    }

    Instant instant(String member) {
        return toInstant(payload.get(member));
    }

    static UUID toUuid(Object value) {
        try {
            return value instanceof String text ? UUID.fromString(text) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static Instant toInstant(Object value) {
        try {
            return value instanceof String text ? Instant.parse(text) : null;
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
