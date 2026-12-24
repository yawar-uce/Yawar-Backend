package ec.yawar.traceability.domain.chain;

import static ec.yawar.traceability.domain.chain.ChainEvent.DISPATCH_CONFIRMED;
import static ec.yawar.traceability.domain.chain.ChainEvent.DONATION_RECORDED;
import static ec.yawar.traceability.domain.chain.ChainEvent.RESERVATION_RELEASED;
import static ec.yawar.traceability.domain.chain.ChainEvent.UNITS_DELIVERED;
import static ec.yawar.traceability.domain.chain.ChainEvent.UNITS_RESERVED;
import static ec.yawar.traceability.domain.chain.ChainEvent.UNIT_AVAILABLE;
import static ec.yawar.traceability.domain.chain.ChainEvent.UNIT_BLOCKED;
import static ec.yawar.traceability.domain.chain.ChainEvent.UNIT_DISCARDED;
import static ec.yawar.traceability.domain.chain.ChainEvent.UNIT_EXPIRED;
import static ec.yawar.traceability.domain.chain.ChainEvent.UNIT_REGISTERED;

import ec.yawar.traceability.domain.chain.UnitChain.Destination;
import ec.yawar.traceability.domain.chain.UnitChain.Donation;
import ec.yawar.traceability.domain.chain.UnitChain.Excursion;
import ec.yawar.traceability.domain.chain.UnitChain.MissingLink;
import ec.yawar.traceability.domain.chain.UnitChain.Reservation;
import ec.yawar.traceability.domain.chain.UnitChain.ReservationStatus;
import ec.yawar.traceability.domain.chain.UnitChain.State;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Builds the chain of one unit. Inside an aggregate the version decides which event is newer; between aggregates, which
 * have no common version, the instant does.
 */
final class ChainBuilder {

    private static final Comparator<ChainEvent> BY_VERSION = Comparator.comparingLong(ChainEvent::aggregateVersion)
            .thenComparing(ChainEvent::occurredAt).thenComparing(ChainEvent::eventId);
    private static final Comparator<ChainEvent> BY_TIME = Comparator.comparing(ChainEvent::occurredAt)
            .thenComparing(ChainEvent::eventId);

    private final UUID unit;
    private final List<ChainEvent> all;
    /** The events of the unit itself, the newest version last. */
    private final List<ChainEvent> own;
    private final Set<MissingLink> missing = EnumSet.noneOf(MissingLink.class);
    private final Set<ChainEvent> timeline = new LinkedHashSet<>();

    /** A state the unit was in from some instant on. */
    private record Step(Instant at, State state, String reason) {
    }

    private record Stay(UUID fridge, Instant from, Instant to) {
    }

    ChainBuilder(UUID unit, Collection<ChainEvent> events) {
        this.unit = unit;
        this.all = List.copyOf(events);
        this.own = all.stream().filter(e -> e.isOfUnit() && unit.equals(e.uuid("unitId"))).sorted(BY_VERSION).toList();
    }

    UnitChain build() {
        all.stream().filter(e -> e.refs().contains(new Ref(Ref.Kind.UNIT, unit))).forEach(timeline::add);
        if (own.stream().noneMatch(e -> e.is(UNIT_REGISTERED))) {
            missing.add(MissingLink.REGISTRATION);
        }
        Donation donation = donation();
        List<Reservation> reservations = reservationIds().stream().map(this::reservation)
                .sorted(Comparator.comparing(ChainBuilder::firstInstant, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Reservation::reservationId)).toList();
        Reservation left = reservations.stream().filter(r -> r.status() == ReservationStatus.DISPATCHED
                || r.status() == ReservationStatus.DELIVERED).reduce((a, b) -> b).orElse(null);
        Destination destination = left == null ? null : new Destination(left.hospitalCode(), left.requestId(),
                left.reservationId(), left.dispatchedAt(), left.deliveredAt());
        List<Excursion> affecting = affectingExcursions().stream().map(id -> excursion(id, true)).toList();
        if (affecting.stream().anyMatch(e -> e.startedAt() == null)) {
            missing.add(MissingLink.EXCURSION);
        }
        Instant lastEventAt = timeline.stream().map(ChainEvent::occurredAt).max(Comparator.naturalOrder()).orElse(null);
        List<Excursion> excursions = Stream.concat(affecting.stream(), excursionsOfTheFridge(left).stream())
                .sorted(Comparator.comparing(Excursion::startedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Excursion::excursionId)).toList();
        Step now = state(reservations);
        return new UnitChain(unit, latest(e -> e.text("component")), latest(e -> e.text("bloodType")), now.state(),
                now.reason(), latest(e -> e.uuid("bankId")), latest(e -> e.uuid("fridgeId")),
                latest(e -> e.instant("collectedAt")), latest(e -> e.instant("expiresAt")), Set.copyOf(missing),
                donation, excursions, reservations, destination, timeline.stream().sorted(BY_TIME).toList(),
                lastEventAt);
    }

    /** The newest value that the events of the unit give. */
    private <T> T latest(Function<ChainEvent, T> member) {
        T found = null;
        for (ChainEvent event : own) {
            T value = member.apply(event);
            found = value != null ? value : found;
        }
        return found;
    }

    // --- donation -------------------------------------------------------------------------------------------------

    private Donation donation() {
        UUID id = latest(e -> e.uuid("donationId"));
        ChainEvent recorded = id == null ? null : newest(DONATION_RECORDED, "donationId", id);
        if (recorded == null) {
            missing.add(MissingLink.DONATION);
            return id == null ? null : new Donation(id, null, null, null, null);
        }
        timeline.add(recorded);
        return new Donation(id, recorded.uuid("donorId"), recorded.uuid("appointmentId"), recorded.uuid("pointId"),
                recorded.instant("donatedAt"));
    }

    // --- reservations ---------------------------------------------------------------------------------------------

    /** Every reservation that some event ties to this unit. */
    private Set<UUID> reservationIds() {
        Set<UUID> ids = new LinkedHashSet<>();
        own.forEach(e -> ids.add(e.uuid("reservationId")));
        all.stream().filter(e -> (e.isOfReservation() || e.isOfRequest()) && e.units().contains(unit))
                .forEach(e -> ids.add(e.uuid("reservationId")));
        ids.removeIf(Objects::isNull);
        return ids;
    }

    private Reservation reservation(UUID id) {
        ChainEvent reserved = newest(UNITS_RESERVED, "reservationId", id);
        ChainEvent released = newest(RESERVATION_RELEASED, "reservationId", id);
        ChainEvent dispatched = newest(DISPATCH_CONFIRMED, "reservationId", id);
        ChainEvent delivered = newest(UNITS_DELIVERED, "reservationId", id);
        Stream.of(reserved, released, dispatched, delivered).filter(Objects::nonNull).forEach(timeline::add);
        ChainEvent taken = takenFrom(id);

        List<ChainEvent> naming = all.stream().filter(e -> (e.isOfReservation() || e.isOfRequest())
                && id.equals(e.uuid("reservationId")) && e.uuid("requestId") != null).sorted(BY_TIME).toList();
        UUID request = naming.isEmpty() ? null : naming.getFirst().uuid("requestId");
        String hospital = request == null ? null : hospital(id, request);

        if (reserved == null) {
            missing.add(MissingLink.RESERVATION);
        }
        if (hospital == null) {
            missing.add(MissingLink.REQUEST);
        }
        if (delivered != null && dispatched == null) {
            missing.add(MissingLink.DISPATCH);
        }
        ReservationStatus status;
        if (delivered != null) {
            status = ReservationStatus.DELIVERED;
        } else if (dispatched != null) {
            status = ReservationStatus.DISPATCHED;
        } else if (released != null || taken != null) {
            status = ReservationStatus.RELEASED;
        } else {
            status = reserved != null ? ReservationStatus.RESERVED : ReservationStatus.UNKNOWN;
        }
        boolean over = status == ReservationStatus.RELEASED;
        return new Reservation(id, request, hospital, status, at(reserved), at(dispatched), at(delivered),
                over ? at(released != null ? released : taken) : null,
                over && released != null ? released.text("reason") : null);
    }

    /** The event that blocked or discarded the unit while this reservation held it. */
    private ChainEvent takenFrom(UUID reservation) {
        return own.stream().filter(e -> (e.is(UNIT_BLOCKED) || e.is(UNIT_DISCARDED))
                && reservation.equals(e.uuid("reservationId"))).findFirst().orElse(null);
    }

    /** The hospital of a request. Its events join the timeline, except those about a reservation of other units. */
    private String hospital(UUID reservation, UUID request) {
        String hospital = null;
        for (ChainEvent event : all) {
            if (event.isOfRequest() && request.equals(event.uuid("requestId"))) {
                hospital = event.text("hospitalCode") != null ? event.text("hospitalCode") : hospital;
                UUID about = event.uuid("reservationId");
                if (about == null || about.equals(reservation)) {
                    timeline.add(event);
                }
            }
        }
        return hospital;
    }

    // --- state ----------------------------------------------------------------------------------------------------

    private Step state(List<Reservation> reservations) {
        Step now = own.isEmpty() ? new Step(Instant.MIN, State.UNKNOWN, null) : ownState(own.getLast());
        if (now.state() == State.DISCARDED) {
            return now;
        }
        for (Reservation reservation : reservations) {
            Step step = stepOf(reservation);
            if (step != null && step.at().isAfter(now.at())) {
                now = step;
            }
        }
        return now;
    }

    private static Step ownState(ChainEvent last) {
        return switch (last.eventType()) {
            case UNIT_AVAILABLE -> new Step(last.occurredAt(), State.AVAILABLE, null);
            case UNIT_BLOCKED -> new Step(last.occurredAt(), State.QUARANTINE, last.text("cause"));
            case UNIT_DISCARDED -> new Step(last.occurredAt(), State.DISCARDED, last.text("reason"));
            case UNIT_EXPIRED -> new Step(last.occurredAt(), State.DISCARDED, "EXPIRED");
            default -> new Step(last.occurredAt(), State.QUARANTINE, null);
        };
    }

    private Step stepOf(Reservation r) {
        return switch (r.status()) {
            case DELIVERED -> new Step(r.deliveredAt(), State.DELIVERED, null);
            case DISPATCHED -> new Step(r.dispatchedAt(), State.IN_TRANSIT, null);
            case RESERVED -> new Step(r.reservedAt(), State.RESERVED, null);
            case RELEASED -> {
                ChainEvent released = newest(RESERVATION_RELEASED, "reservationId", r.reservationId());
                if (released != null && released.units().contains(unit)) {
                    yield new Step(r.releasedAt(), State.AVAILABLE, null);
                }
                // It did not go back to the stock with the others: the event that took it away says why.
                yield takenFrom(r.reservationId()) != null ? null : new Step(r.releasedAt(), State.UNKNOWN, null);
            }
            case UNKNOWN -> null;
        };
    }

    // --- excursions -----------------------------------------------------------------------------------------------

    private Set<UUID> affectingExcursions() {
        Set<UUID> ids = new LinkedHashSet<>();
        own.forEach(e -> ids.add(e.uuid("excursionId")));
        ids.remove(null);
        return ids;
    }

    private Excursion excursion(UUID id, boolean affected) {
        List<ChainEvent> events = all.stream().filter(e -> e.isOfExcursion() && id.equals(e.uuid("excursionId")))
                .sorted(BY_VERSION).toList();
        timeline.addAll(events);
        Function<Function<ChainEvent, ?>, Object> newest = member -> events.stream().map(member)
                .filter(Objects::nonNull).reduce((a, b) -> b).orElse(null);
        return new Excursion(id, (UUID) newest.apply(e -> e.uuid("fridgeId")),
                (String) newest.apply(e -> e.text("label")), (Instant) newest.apply(e -> e.instant("startedAt")),
                (Instant) newest.apply(e -> e.instant("endedAt")),
                (Boolean) newest.apply(e -> e.bool("exceededAllowedTime")),
                (BigDecimal) newest.apply(e -> e.number("minTemperature")),
                (BigDecimal) newest.apply(e -> e.number("maxTemperature")), affected,
                (Boolean) newest.apply(e -> e.bool("demo")));
    }

    /** The excursions of a fridge that overlap the time the unit was in it, except those that affected the unit. */
    private List<Excursion> excursionsOfTheFridge(Reservation left) {
        List<Stay> stays = stays(left);
        Set<UUID> affecting = affectingExcursions();
        Map<UUID, Instant> started = new TreeMap<>();
        Map<UUID, Instant> ended = new TreeMap<>();
        Map<UUID, UUID> fridges = new TreeMap<>();
        for (ChainEvent event : all) {
            UUID id = event.isOfExcursion() ? event.uuid("excursionId") : null;
            if (id == null || affecting.contains(id) || event.uuid("fridgeId") == null
                    || event.instant("startedAt") == null) {
                continue;
            }
            fridges.put(id, event.uuid("fridgeId"));
            started.put(id, event.instant("startedAt"));
            if (event.instant("endedAt") != null) {
                ended.put(id, event.instant("endedAt"));
            }
        }
        List<Excursion> found = new ArrayList<>();
        fridges.forEach((id, fridge) -> {
            Instant end = ended.get(id);
            boolean inside = stays.stream().anyMatch(stay -> stay.fridge().equals(fridge)
                    && (stay.to() == null || started.get(id).isBefore(stay.to()))
                    && (end == null || end.isAfter(stay.from())));
            if (inside) {
                found.add(excursion(id, false));
            }
        });
        return found;
    }

    /** From each event that names the fridge until the next one with another fridge, or until the unit left it. */
    private List<Stay> stays(Reservation left) {
        Instant gone = left == null ? null : left.dispatchedAt() != null ? left.dispatchedAt() : left.deliveredAt();
        if (!own.isEmpty() && (own.getLast().is(UNIT_DISCARDED) || own.getLast().is(UNIT_EXPIRED))) {
            Instant discarded = own.getLast().occurredAt();
            gone = gone == null || discarded.isBefore(gone) ? discarded : gone;
        }
        List<Stay> stays = new ArrayList<>();
        UUID fridge = null;
        Instant from = null;
        for (ChainEvent event : own) {
            UUID named = event.uuid("fridgeId");
            if (named == null || named.equals(fridge)) {
                continue;
            }
            if (fridge != null) {
                stays.add(new Stay(fridge, from, event.occurredAt()));
            }
            fridge = named;
            from = event.occurredAt();
        }
        if (fridge != null) {
            stays.add(new Stay(fridge, from, gone));
        }
        return stays;
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private ChainEvent newest(String type, String member, UUID id) {
        return all.stream().filter(e -> e.is(type) && id.equals(e.uuid(member))).max(BY_VERSION).orElse(null);
    }

    private static Instant at(ChainEvent event) {
        return event == null ? null : event.occurredAt();
    }

    private static Instant firstInstant(Reservation r) {
        return Stream.of(r.reservedAt(), r.dispatchedAt(), r.deliveredAt(), r.releasedAt()).filter(Objects::nonNull)
                .findFirst().orElse(null);
    }
}
