package ec.yawar.analytics.domain.event;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * For each event type, the members of its payload that may be stored. Anything else is dropped: a member a producer
 * adds tomorrow is not stored until someone lists it here.
 *
 * <p>What is in no list, on purpose:
 * <ul>
 *   <li>{@code donorId} and {@code userId}: the history has no person in it. For the same reason the envelope
 *       {@code aggregateId} of every {@code donors.*} event, which is the donor id, is not stored either.</li>
 *   <li>{@code donationId} of a unit and {@code appointmentId} of a donation: with them a unit, and so a blood type,
 *       could be followed back to an appointment.</li>
 *   <li>Free text ({@code label}, {@code pointName}, {@code pointAddress}): nobody checks what is written in it.</li>
 * </ul>
 *
 * <p>A listed member keeps a scalar or a list of scalars; an object in its place is dropped, so nothing can travel
 * inside one. The members that are objects ({@code units}, {@code totals} and each total, which is a number and
 * whether it is masked) list what is kept inside them.
 */
public final class AllowedFields {

    /** The aggregate of these events is the donor. */
    private static final String DONORS = "donors.";

    /**
     * A member that may be stored. With nothing inside it keeps a scalar or a list of scalars; otherwise it is an
     * object, or a list of objects, of which only the members inside are kept.
     */
    private record Member(Map<String, Member> inside) {

        boolean plain() {
            return inside.isEmpty();
        }
    }

    private final Map<String, Map<String, Member>> lists;

    private AllowedFields(Map<String, Map<String, Member>> lists) {
        this.lists = lists;
    }

    public static AllowedFields ofTheNetwork() {
        Lists lists = new Lists();
        lists.type("donors.donor.registered", "registrationSource", "registeredAt", "testAccount");
        lists.type("donors.eligibility.changed", "eligible", "profileComplete");
        lists.type("donors.profile.completed", "completedAt");
        lists.type("donors.consent.granted", "purpose", "policyVersion", "grantedAt");
        lists.type("donors.consent.revoked", "purpose", "revokedAt");

        lists.type("appointments.appointment.booked", "appointmentId", "slotId", "pointId", "date", "startsAt");
        lists.type("appointments.appointment.cancelled", "appointmentId", "slotId", "pointId", "date", "reason");
        lists.type("appointments.donation.recorded", "donationId", "pointId", "donatedAt", "date");

        lists.type("inventory.unit.registered", "unitId", "bankId", "component", "collectedAt", "expiresAt", "status");
        lists.type("inventory.unit.available", "unitId", "bankId", "bloodType", "component", "expiresAt", "fridgeId");
        lists.type("inventory.unit.blocked", "unitId", "bankId", "bloodType", "component", "cause", "fridgeId",
                "excursionId", "reservationId");
        lists.type("inventory.unit.discarded", "unitId", "bankId", "bloodType", "component", "reason", "excursionId",
                "reservationId");
        lists.type("inventory.unit.expired", "unitId", "bankId", "bloodType", "component", "expiresAt");
        lists.type("inventory.units.reserved", "reservationId", "requestId", "bloodType", "component", "quantity",
                "expiresAt", "units.unitId", "units.bankId", "units.expiresAt", "units.fridgeId");
        lists.type("inventory.reservation.rejected", "reservationId", "requestId", "bloodType", "component", "quantity",
                "reason");
        lists.type("inventory.reservation.released", "reservationId", "requestId", "reason", "unitIds");
        lists.type("inventory.dispatch.confirmed", "reservationId", "requestId", "unitIds");
        lists.type("inventory.units.delivered", "reservationId", "requestId", "unitIds");
        lists.type("inventory.command.rejected", "commandType", "reservationId", "requestId", "reason", "code");
        lists.type("inventory.stock.critical", "bankId", "bloodType", "component", "available", "minimum");

        lists.type("coldchain.excursion.started", "demo", "excursionId", "fridgeId", "locationId", "startedAt",
                "temperature", "rangeMin", "rangeMax", "detectedAt", "detectedLate");
        lists.type("coldchain.excursion.detected", "demo", "excursionId", "fridgeId", "locationId", "startedAt",
                "exceededAt", "allowedSeconds", "temperature", "rangeMin", "rangeMax", "detectedAt", "detectedLate");
        lists.type("coldchain.excursion.closed", "demo", "excursionId", "fridgeId", "locationId", "startedAt", "endedAt",
                "durationSeconds", "exceededAllowedTime", "minTemperature", "maxTemperature");

        String[] request = {"requestId", "hospitalCode", "bloodType", "component", "quantity", "priority"};
        lists.type("distribution.request.created", request);
        lists.type("distribution.request.reserved", request).and("reservationId", "reservedUntil", "unitIds");
        lists.type("distribution.request.dispatched", request).and("reservationId", "unitIds", "reason");
        lists.type("distribution.request.delivered", request).and("reservationId", "unitIds");
        lists.type("distribution.request.rejected", request).and("reservationId", "reason");
        lists.type("distribution.request.cancelled", request).and("reservationId", "reason");
        lists.type("distribution.request.failed", request).and("reservationId", "reason");

        lists.type("notifications.notification.sent", "deliveryId", "notificationId", "channel", "template");
        lists.type("notifications.notification.failed", "deliveryId", "notificationId", "channel", "template",
                "errorCode");

        lists.type("campaigns.campaign.launched", "campaignId", "origin", "demo", "bloodType", "pointId", "templateId",
                "templateVersion", "launchedAt", "closesAt");
        lists.type("campaigns.campaign.closed", "campaignId", "origin", "demo", "bloodType", "pointId", "launchedAt",
                "closedAt", "closeReason", "totals.invited.value", "totals.invited.masked",
                "totals.appointments.value", "totals.appointments.masked", "totals.donations.value",
                "totals.donations.masked");
        return new AllowedFields(lists.done());
    }

    /** The event types that have a list. */
    public Set<String> eventTypes() {
        return lists.keySet();
    }

    /** The names allowed for that type: the member, and for an object or a list of objects the members inside it. */
    public Map<String, Set<String>> of(String eventType) {
        Map<String, Set<String>> names = new LinkedHashMap<>();
        lists.getOrDefault(eventType, Map.of()).forEach((name, member) -> names.put(name, member.inside().keySet()));
        return names;
    }

    /** Every member that may be stored of that type, as a path with dots: {@code units.unitId}. */
    public Set<String> paths(String eventType) {
        Set<String> paths = new LinkedHashSet<>();
        paths("", lists.getOrDefault(eventType, Map.of()), paths);
        return paths;
    }

    private static void paths(String prefix, Map<String, Member> members, Set<String> paths) {
        members.forEach((name, member) -> {
            if (member.plain()) {
                paths.add(prefix + name);
            } else {
                paths(prefix + name + ".", member.inside(), paths);
            }
        });
    }

    /** What may be stored of that event. */
    public StoredEvent keep(IncomingEvent event) {
        Map<String, Member> allowed = lists.get(event.eventType());
        Map<String, Object> kept = allowed == null || event.payload() == null ? Map.of()
                : members(event.payload(), allowed);
        String aggregateId = event.eventType().startsWith(DONORS) ? "" : event.aggregateId();
        return new StoredEvent(event.eventId(), event.eventType(), event.producer(), aggregateId,
                event.aggregateVersion(), event.occurredAt(), event.schemaVersion(), event.correlationId(),
                allowed != null, kept);
    }

    private static final Object DROPPED = new Object();

    /** Of an object, the members that are listed, each with what it may keep. */
    private static Map<String, Object> members(Map<?, ?> object, Map<String, Member> listed) {
        Map<String, Object> kept = new LinkedHashMap<>();
        listed.forEach((name, member) -> {
            if (object.containsKey(name)) {
                Object safe = member.plain() ? scalars(object.get(name)) : objects(object.get(name), member.inside());
                if (safe != DROPPED) {
                    kept.put(name, safe);
                }
            }
        });
        return Collections.unmodifiableMap(kept);
    }

    /** A scalar, or the scalars of a list. An object is never kept under a plain member. */
    private static Object scalars(Object value) {
        if (value instanceof Map<?, ?>) {
            return DROPPED;
        }
        if (value instanceof List<?> list) {
            return list.stream().filter(AllowedFields::scalar).toList();
        }
        return scalar(value) ? value : DROPPED;
    }

    /** The listed members of an object, or of each object of a list. */
    private static Object objects(Object value, Map<String, Member> inside) {
        if (value instanceof Map<?, ?> object) {
            return members(object, inside);
        }
        if (value instanceof List<?> list) {
            List<Object> kept = new ArrayList<>();
            for (Object element : list) {
                if (element instanceof Map<?, ?> object) {
                    kept.add(members(object, inside));
                }
            }
            return Collections.unmodifiableList(kept);
        }
        return value == null ? null : DROPPED;
    }

    private static boolean scalar(Object value) {
        return value == null || value instanceof String || value instanceof Number || value instanceof Boolean;
    }

    /** Builds the lists in the order they are written. A dot in a name goes inside an object. */
    private static final class Lists {

        private final Map<String, Map<String, Member>> lists = new LinkedHashMap<>();
        private Map<String, Member> current;

        Lists type(String eventType, String... paths) {
            current = new LinkedHashMap<>();
            if (lists.put(eventType, current) != null) {
                throw new IllegalStateException(eventType + " is listed twice");
            }
            return and(paths);
        }

        Lists and(String... paths) {
            for (String path : paths) {
                Map<String, Member> level = current;
                for (String name : path.split("\\.")) {
                    level = level.computeIfAbsent(name, added -> new Member(new LinkedHashMap<>())).inside();
                }
            }
            return this;
        }

        Map<String, Map<String, Member>> done() {
            return Collections.unmodifiableMap(lists);
        }
    }
}
