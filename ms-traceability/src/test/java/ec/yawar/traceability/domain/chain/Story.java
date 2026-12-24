package ec.yawar.traceability.domain.chain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** The events of one unit, with the payloads of the contracts, one minute apart. */
public final class Story {

    public static final Instant START = Instant.parse("2026-12-18T14:00:00Z");

    public final UUID unit = UUID.randomUUID();
    public final UUID other = UUID.randomUUID();
    public final UUID donation = UUID.randomUUID();
    public final UUID donor = UUID.randomUUID();
    public final UUID bank = UUID.randomUUID();
    public final UUID fridge = UUID.randomUUID();
    public final List<ChainEvent> events = new ArrayList<>();
    private Instant now = START;
    private long unitVersion;

    public Story donated() {
        return add("appointments.donation.recorded", donation, 1, "donationId", donation, "donorId", donor,
                "appointmentId", UUID.randomUUID(), "pointId", bank, "donatedAt", START, "date", "2026-12-18");
    }

    public Story registered() {
        return add("inventory.unit.registered", unit, unitVersion++, "unitId", unit, "donationId", donation, "bankId",
                bank, "component", "RBC", "collectedAt", START, "expiresAt", START.plus(Duration.ofDays(35)), "status",
                "QUARANTINE");
    }

    public Story skipMinutes(int minutes) {
        now = now.plusSeconds(60L * minutes);
        return this;
    }

    /** A change of the unit whose event is added by hand. */
    public Story skipAVersion() {
        unitVersion++;
        return this;
    }

    public Story available() {
        return available(fridge);
    }

    public Story available(UUID inFridge) {
        return add("inventory.unit.available", unit, unitVersion++, "unitId", unit, "donationId", donation, "bankId",
                bank, "bloodType", "O_NEG", "component", "RBC", "expiresAt", START.plus(Duration.ofDays(35)),
                "fridgeId", inFridge);
    }

    public Story blocked(String cause, UUID excursion, UUID reservation) {
        return add("inventory.unit.blocked", unit, unitVersion++, "unitId", unit, "bankId", bank, "bloodType", "O_NEG",
                "component", "RBC", "cause", cause, "fridgeId", fridge, "excursionId", excursion, "reservationId",
                reservation);
    }

    public Story discarded(String reason, UUID excursion, UUID reservation) {
        return add("inventory.unit.discarded", unit, unitVersion++, "unitId", unit, "bankId", bank, "bloodType",
                "O_NEG", "component", "RBC", "reason", reason, "excursionId", excursion, "reservationId", reservation);
    }

    public Story expired() {
        return add("inventory.unit.expired", unit, unitVersion++, "unitId", unit, "bankId", bank, "component", "RBC",
                "expiresAt", START.plus(Duration.ofDays(35)));
    }

    public Story requested(UUID request, String hospital) {
        return add("distribution.request.created", request, 0, "requestId", request, "hospitalCode", hospital,
                "bloodType", "O_NEG", "component", "RBC", "quantity", 2, "priority", "URGENT");
    }

    public Story reserved(UUID reservation, UUID request) {
        unitVersion++;
        return add("inventory.units.reserved", reservation, 1, "reservationId", reservation, "requestId", request,
                "bloodType", "O_NEG", "component", "RBC", "quantity", 2, "expiresAt", now.plusSeconds(3600), "units",
                List.of(Map.of("unitId", unit.toString(), "bankId", bank.toString(), "fridgeId", fridge.toString()),
                        Map.of("unitId", other.toString(), "bankId", bank.toString())));
    }

    public Story released(UUID reservation, UUID request, String reason, UUID... freed) {
        unitVersion++;
        return add("inventory.reservation.released", reservation, 2, "reservationId", reservation, "requestId",
                request, "reason", reason, "unitIds", strings(freed));
    }

    public Story dispatched(UUID reservation, UUID request) {
        unitVersion++;
        return add("inventory.dispatch.confirmed", reservation, 2, "reservationId", reservation, "requestId", request,
                "unitIds", strings(unit, other));
    }

    public Story delivered(UUID reservation, UUID request) {
        unitVersion++;
        return add("inventory.units.delivered", reservation, 3, "reservationId", reservation, "requestId", request,
                "unitIds", strings(unit, other));
    }

    public Story excursion(UUID id, UUID inFridge, boolean exceeded) {
        Instant started = now;
        add("coldchain.excursion.started", id, 1, "excursionId", id, "fridgeId", inFridge, "label", "Refrigerador 1",
                "startedAt", started, "demo", false);
        if (exceeded) {
            add("coldchain.excursion.detected", id, 2, "excursionId", id, "fridgeId", inFridge, "label",
                    "Refrigerador 1", "startedAt", started, "demo", false);
        }
        return add("coldchain.excursion.closed", id, 3, "excursionId", id, "fridgeId", inFridge, "label",
                "Refrigerador 1", "startedAt", started, "endedAt", now, "exceededAllowedTime", exceeded,
                "minTemperature", 6.2, "maxTemperature", 6.8, "demo", false);
    }

    public Story add(String type, UUID aggregate, long version, Object... members) {
        Map<String, Object> payload = new HashMap<>();
        for (int i = 0; i < members.length; i += 2) {
            Object value = members[i + 1];
            payload.put((String) members[i], value instanceof UUID || value instanceof Instant ? value.toString() : value);
        }
        events.add(new ChainEvent(events.size() + 1L, UUID.randomUUID(), type, aggregate.toString(), version, now,
                "ms-" + type.substring(0, type.indexOf('.')), payload));
        now = now.plusSeconds(60);
        return this;
    }

    public Instant at(String type) {
        return events.stream().filter(e -> e.eventType().equals(type)).reduce((a, b) -> b).orElseThrow().occurredAt();
    }

    public List<ChainEvent> without(Predicate<ChainEvent> lost) {
        return events.stream().filter(lost.negate()).toList();
    }

    public List<ChainEvent> without(String type) {
        return without(e -> e.eventType().equals(type));
    }

    private static List<String> strings(UUID... ids) {
        return java.util.Arrays.stream(ids).map(UUID::toString).toList();
    }
}
