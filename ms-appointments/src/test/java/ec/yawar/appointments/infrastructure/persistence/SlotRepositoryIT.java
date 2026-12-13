package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotId;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SlotRepositoryIT extends AbstractPersistenceIT {

    // The repository also compares with the database now() ("future" slots), so this must stay in the future for as
    // long as the test lives: 2090, like AbstractAppointmentsIT.
    private static final Instant T0 = Instant.parse("2090-06-14T13:00:00Z");

    @Autowired DonationPointRepository points;
    @Autowired SlotRepository slots;

    DonationPoint point;

    @BeforeEach
    void savePoint() {
        point = points.save(fixedPoint("A"));
    }

    private Slot slot(int hoursAfter, int capacity) {
        return Slot.open(new SlotId(UUID.randomUUID()), point.getId(), T0.plusSeconds(3600L * hoursAfter), capacity);
    }

    private int booked(Slot s) {
        return jdbc.sql("SELECT booked FROM slot WHERE point_id = ? AND starts_at = ?")
                .params(s.pointId().value(), s.startsAt().atOffset(java.time.ZoneOffset.UTC)).query(Integer.class)
                .single();
    }

    @Test
    void saveAllIfAbsentIsIdempotentAndKeepsBookedCounts() {
        Slot a = slot(0, 3);
        Slot b = slot(1, 3);
        assertThat(slots.saveAllIfAbsent(List.of(a, b))).isEqualTo(2);
        jdbc.sql("UPDATE slot SET booked = 2 WHERE id = ?").param(a.id().value()).update();

        // Same start, different id and capacity: ignored by UNIQUE(point_id, starts_at).
        int again = slots.saveAllIfAbsent(List.of(slot(0, 5), slot(1, 5), slot(2, 3)));

        assertThat(again).isEqualTo(1);
        assertThat(booked(a)).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM slot").query(Long.class).single()).isEqualTo(3);
    }

    @Test
    void findFreeReturnsOnlySlotsWithPlacesInTheRange() {
        Slot free = slot(0, 2);
        Slot full = slot(1, 1);
        Slot later = slot(5, 2);
        slots.saveAllIfAbsent(List.of(free, full, later));
        jdbc.sql("UPDATE slot SET booked = 1 WHERE id = ?").param(full.id().value()).update();

        List<Slot> found = slots.findFree(point.getId(), T0, T0.plusSeconds(3 * 3600L));

        assertThat(found).extracting(Slot::id).containsExactly(free.id());
        assertThat(slots.findFree(point.getId(), T0, T0.plusSeconds(6 * 3600L))).extracting(Slot::id)
                .containsExactly(free.id(), later.id());
    }

    @Test
    void deleteFreeFutureNotInKeepsBookedPastAndListedSlots() {
        Slot past = slot(-5, 2);
        Slot booked = slot(1, 2);
        Slot kept = slot(2, 2);
        Slot stale = slot(3, 2);
        slots.saveAllIfAbsent(List.of(past, booked, kept, stale));
        jdbc.sql("UPDATE slot SET booked = 1 WHERE id = ?").param(booked.id().value()).update();

        int deleted = slots.deleteFreeFutureNotIn(point.getId(), T0, List.of(kept.id()));

        assertThat(deleted).isEqualTo(1);
        assertThat(jdbc.sql("SELECT id FROM slot").query(UUID.class).list())
                .containsExactlyInAnyOrder(past.id().value(), booked.id().value(), kept.id().value());
    }

    @Test
    void deleteWithEmptyKeepSetRemovesAllFreeFutureSlots() {
        Slot a = slot(0, 2);
        Slot b = slot(1, 2);
        slots.saveAllIfAbsent(List.of(a, b));
        jdbc.sql("UPDATE slot SET booked = 1 WHERE id = ?").param(b.id().value()).update();

        assertThat(slots.deleteFreeFutureNotIn(point.getId(), T0, List.of())).isEqualTo(1);
    }

    @Test
    void deleteNeverTouchesSlotsInThePastOfTheDatabaseClock() {
        Instant now = Instant.now();
        Slot past = Slot.open(new SlotId(UUID.randomUUID()), point.getId(), now.minusSeconds(7200), 2);
        slots.saveAllIfAbsent(List.of(past));

        int deleted = slots.deleteFreeFutureNotIn(point.getId(), now.minusSeconds(10L * 86400), List.of());

        assertThat(deleted).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM slot").query(Long.class).single()).isEqualTo(1);
    }

    private Slot like(Slot s, int capacity) {
        return Slot.open(new SlotId(UUID.randomUUID()), s.pointId(), s.startsAt(), capacity);
    }

    @Test
    void capacityIncreaseReachesFreeAndBookedSlotsAlike() {
        Slot free = slot(0, 3);
        Slot withBooking = slot(1, 3);
        slots.saveAllIfAbsent(List.of(free, withBooking));
        jdbc.sql("UPDATE slot SET booked = 1 WHERE id = ?").param(withBooking.id().value()).update();
        Slot fresh = slot(2, 5);

        // The job path (DO NOTHING) never changes an existing slot.
        assertThat(slots.saveAllIfAbsent(List.of(like(free, 5)))).isZero();
        assertThat(capacity(free)).isEqualTo(3);

        int changed = slots.upsertFreeFuture(List.of(like(free, 5), like(withBooking, 5), fresh));

        assertThat(changed).isEqualTo(3); // both existing slots updated, the new one inserted
        assertThat(capacity(free)).isEqualTo(5);
        assertThat(capacity(withBooking)).isEqualTo(5);
        assertThat(booked(withBooking)).isEqualTo(1);
        assertThat(capacity(fresh)).isEqualTo(5);
        assertThat(slots.upsertFreeFuture(List.of(like(free, 5)))).isZero(); // same capacity: no change
    }

    @Test
    void capacityDecreaseNeverGoesBelowBooked() {
        Slot free = slot(0, 5);
        Slot withBooking = slot(1, 5);
        slots.saveAllIfAbsent(List.of(free, withBooking));
        jdbc.sql("UPDATE slot SET booked = 4 WHERE id = ?").param(withBooking.id().value()).update();

        slots.upsertFreeFuture(List.of(like(free, 2), like(withBooking, 2)));

        assertThat(capacity(free)).isEqualTo(2);
        assertThat(capacity(withBooking)).isEqualTo(4); // GREATEST(2, booked = 4)
        assertThat(booked(withBooking)).isEqualTo(4);
        assertThat(jdbc.sql("SELECT count(*) FROM slot WHERE booked > capacity").query(Long.class).single()).isZero();
    }

    @Test
    void aCapacityEditOfABookedSlotFollowsTheScheduleAndKeepsEveryBooking() {
        Slot withBooking = slot(0, 3);
        slots.saveAllIfAbsent(List.of(withBooking));
        jdbc.sql("UPDATE slot SET booked = 2 WHERE id = ?").param(withBooking.id().value()).update();

        assertThat(slots.upsertFreeFuture(List.of(like(withBooking, 10)))).isEqualTo(1);
        assertThat(capacity(withBooking)).isEqualTo(10);
        assertThat(slots.upsertFreeFuture(List.of(like(withBooking, 1)))).isEqualTo(1);
        assertThat(capacity(withBooking)).isEqualTo(2);
        assertThat(booked(withBooking)).isEqualTo(2);
        // Already at its floor: nothing to write, the version does not move.
        assertThat(slots.upsertFreeFuture(List.of(like(withBooking, 1)))).isZero();
    }

    private int capacity(Slot s) {
        return jdbc.sql("SELECT capacity FROM slot WHERE point_id = ? AND starts_at = ?")
                .params(s.pointId().value(), s.startsAt().atOffset(java.time.ZoneOffset.UTC)).query(Integer.class)
                .single();
    }

    @Test
    void findFreeForPointsGroupsFreeSlotsOfSeveralPointsInOneQuery() {
        DonationPoint other = points.save(fixedPoint("B"));
        Slot a1 = slot(0, 2);
        Slot a2 = slot(1, 1);
        Slot aOutside = slot(30, 2);
        Slot b1 = Slot.open(new SlotId(UUID.randomUUID()), other.getId(), T0, 2);
        Slot bFull = Slot.open(new SlotId(UUID.randomUUID()), other.getId(), T0.plusSeconds(3600), 1);
        slots.saveAllIfAbsent(List.of(a1, a2, aOutside, b1, bFull));
        jdbc.sql("UPDATE slot SET booked = 1 WHERE id = ?").param(bFull.id().value()).update();

        var byPoint = slots.findFreeForPoints(List.of(point.getId(), other.getId()), T0, T0.plusSeconds(3600L * 24));

        assertThat(byPoint.get(point.getId())).extracting(Slot::id).containsExactly(a1.id(), a2.id());
        assertThat(byPoint.get(other.getId())).extracting(Slot::id).containsExactly(b1.id());
        assertThat(slots.findFreeForPoints(List.of(), T0, T0.plusSeconds(3600L * 24))).isEmpty();
    }
}
