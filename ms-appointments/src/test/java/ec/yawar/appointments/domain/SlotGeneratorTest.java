package ec.yawar.appointments.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class SlotGeneratorTest {

    // 2027-06-14 is a Monday. 08:00 Guayaquil = 13:00 UTC (UTC-5 all year, no DST).
    private static final Instant MONDAY_06_00 = Instant.parse("2027-06-14T11:00:00Z");

    private static SlotGenerator at(Instant now) {
        return new SlotGenerator(Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void generatesTheScheduleInEcuadorTime() {
        List<Slot> slots = at(MONDAY_06_00).generate(PointFixtures.fixed(), 1);

        assertThat(slots).hasSize(8);
        assertThat(slots.get(0).startsAt()).isEqualTo(Instant.parse("2027-06-14T13:00:00Z"));
        assertThat(slots.get(7).startsAt()).isEqualTo(Instant.parse("2027-06-14T16:30:00Z"));
        assertThat(slots).allMatch(s -> s.capacity() == 4 && s.booked() == 0);
    }

    @Test
    void coversOnlyMatchingWeekdaysInTheHorizon() {
        // two weeks starting on a Monday: two Mondays
        assertThat(at(MONDAY_06_00).generate(PointFixtures.fixed(), 14)).hasSize(16);
    }

    @Test
    void pastSlotsOfTodayAreSkipped() {
        Instant tenOClock = Instant.parse("2027-06-14T15:00:00Z"); // 10:00 local
        List<Slot> slots = at(tenOClock).generate(PointFixtures.fixed(), 1);

        assertThat(slots).hasSize(3); // 10:30, 11:00, 11:30; 10:00 itself is not in the future
        assertThat(slots.get(0).startsAt()).isEqualTo(Instant.parse("2027-06-14T15:30:00Z"));
    }

    @Test
    void localDateDecidesTheDayNotUtc() {
        // 02:00Z on Monday 06-14 is still Sunday 21:00 in Guayaquil: no Sunday schedule, so nothing is generated.
        // A generator that took "today" in UTC would wrongly return Monday's slots.
        Instant sundayNightLocal = Instant.parse("2027-06-14T02:00:00Z");
        assertThat(at(sundayNightLocal).generate(PointFixtures.fixed(), 1)).isEmpty();
    }

    @Test
    void twoSchedulesOnTheSameDayAreBothGeneratedAndSorted() {
        DonationPoint point = DonationPoint.create(PointType.FIXED, "n", "a", PointFixtures.QUITO, null, null,
                List.of(new PointSchedule(DayOfWeek.MONDAY, LocalTime.of(14, 0), LocalTime.of(16, 0), 60, 2),
                        new PointSchedule(DayOfWeek.MONDAY, LocalTime.of(8, 0), LocalTime.of(10, 0), 60, 3)));

        List<Slot> slots = at(MONDAY_06_00).generate(point, 1);

        assertThat(slots).extracting(Slot::startsAt).containsExactly(
                Instant.parse("2027-06-14T13:00:00Z"), Instant.parse("2027-06-14T14:00:00Z"),
                Instant.parse("2027-06-14T19:00:00Z"), Instant.parse("2027-06-14T20:00:00Z"));
        assertThat(slots).extracting(Slot::capacity).containsExactly(3, 3, 2, 2);
    }

    @Test
    void daysOutsideTheValidityWindowProduceNoSlots() {
        DonationPoint drive = PointFixtures.temporary(LocalDate.of(2027, 6, 21), LocalDate.of(2027, 6, 21));

        List<Slot> slots = at(MONDAY_06_00).generate(drive, 21);

        assertThat(slots).hasSize(8);
        assertThat(slots).allMatch(s -> s.startsAt().toString().startsWith("2027-06-21"));
    }

    @Test
    void closedPointGeneratesNothing() {
        DonationPoint point = PointFixtures.fixed();
        point.close();

        assertThat(at(MONDAY_06_00).generate(point, 14)).isEmpty();
    }

    @Test
    void regenerationIsIdempotent() {
        DonationPoint point = PointFixtures.fixed();

        List<Slot> first = at(MONDAY_06_00).generate(point, 14);
        List<Slot> second = at(MONDAY_06_00).generate(point, 14);

        assertThat(second).isEqualTo(first);
        assertThat(first.stream().map(Slot::id).distinct().count()).isEqualTo(first.size());
        assertThat(first.stream().map(Slot::startsAt).distinct().count()).isEqualTo(first.size());
    }

    @Test
    void laterRunOverlapsEarlierOneWithSameIds() {
        DonationPoint point = PointFixtures.fixed();
        List<Slot> early = at(MONDAY_06_00).generate(point, 14);
        List<Slot> later = at(Instant.parse("2027-06-15T11:00:00Z")).generate(point, 14);

        assertThat(later).contains(early.get(early.size() - 1));
    }

    @Test
    void rejectsNonPositiveHorizon() {
        assertThatThrownBy(() -> at(MONDAY_06_00).generate(PointFixtures.fixed(), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
