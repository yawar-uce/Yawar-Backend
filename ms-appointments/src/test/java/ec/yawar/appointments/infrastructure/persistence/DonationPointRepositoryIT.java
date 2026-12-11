package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.StalePointVersionException;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.PointSchedule;
import ec.yawar.appointments.domain.PointStatus;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class DonationPointRepositoryIT extends AbstractPersistenceIT {

    @Autowired DonationPointRepository points;

    @Test
    void roundTripKeepsPointAndSchedules() {
        DonationPoint drive = drive(LocalDate.of(2027, 6, 15), LocalDate.of(2027, 6, 30));

        DonationPoint saved = points.save(drive);
        DonationPoint loaded = points.findById(drive.getId()).orElseThrow();

        assertThat(saved.getVersion()).isZero();
        assertThat(loaded).usingRecursiveComparison().isEqualTo(drive);
        assertThat(loaded.getSchedules()).hasSize(7);
        assertThat(points.findById(PointId.newId())).isEmpty();
    }

    @Test
    void updateReplacesSchedulesAndBumpsTheVersion() {
        DonationPoint point = points.save(fixedPoint("A"));
        point.update("B", "New address", QUITO, null, null,
                List.of(new PointSchedule(DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(11, 0), 30, 2)));

        DonationPoint saved = points.save(point);
        DonationPoint loaded = points.findById(point.getId()).orElseThrow();

        assertThat(saved.getVersion()).isEqualTo(1);
        assertThat(loaded.getVersion()).isEqualTo(1);
        assertThat(loaded.getName()).isEqualTo("B");
        assertThat(loaded.getSchedules()).containsExactly(point.getSchedules().get(0));
    }

    @Test
    void staleVersionIsRejected() {
        DonationPoint stored = points.save(fixedPoint("A"));
        DonationPoint first = points.findById(stored.getId()).orElseThrow();
        DonationPoint second = points.findById(stored.getId()).orElseThrow();
        first.update("first", "addr", QUITO, null, null, first.getSchedules());
        second.update("second", "addr", QUITO, null, null, second.getSchedules());

        points.save(first);

        assertThatThrownBy(() -> points.save(second)).isInstanceOf(StalePointVersionException.class);
        assertThat(points.findById(stored.getId()).orElseThrow().getName()).isEqualTo("first");
    }

    @Test
    void unknownIdWithAVersionAboveZeroIsStale() {
        DonationPoint ghost = DonationPoint.restore(PointId.newId(), ec.yawar.appointments.domain.PointType.FIXED, "n",
                "a", QUITO, null, null, everyDay(), PointStatus.ACTIVE, 4);

        assertThatThrownBy(() -> points.save(ghost)).isInstanceOf(StalePointVersionException.class);
        assertThat(points.findById(ghost.getId())).isEmpty();
    }

    @Test
    void findOpenForBookingMatchesTheDomainRuleOnTheWindowBoundaries() {
        DonationPoint fixed = points.save(fixedPoint("Fixed"));
        DonationPoint drive = points.save(drive(LocalDate.of(2027, 6, 15), LocalDate.of(2027, 6, 30)));
        DonationPoint closedDrive = drive(LocalDate.of(2027, 6, 15), LocalDate.of(2027, 6, 30));
        closedDrive.close();
        points.save(closedDrive);
        DonationPoint closedFixed = fixedPoint("Closed");
        closedFixed.close();
        points.save(closedFixed);

        for (String at : List.of("2027-06-01T12:00:00Z",          // before validFrom: offered in advance
                "2027-06-15T05:00:00Z", "2027-07-01T04:59:59Z",   // 00:00 on validFrom, 23:59:59 on validTo
                "2027-07-01T05:00:00Z", "2028-01-01T00:00:00Z")) { // 00:00 the next day, long after
            Instant instant = Instant.parse(at);
            List<PointId> listed = points.findOpenForBooking(instant).stream().map(DonationPoint::getId).toList();

            assertThat(listed.contains(drive.getId())).as("drive at %s", at).isEqualTo(drive.isOpenForBooking(instant));
            assertThat(listed.contains(fixed.getId())).as("fixed at %s", at).isTrue();
            assertThat(listed).as("closed points at %s", at).doesNotContain(closedDrive.getId(), closedFixed.getId());
        }
        assertThat(points.findOpenForBooking(Instant.parse("2027-07-01T04:59:59Z"))).extracting(DonationPoint::getId)
                .contains(drive.getId());
        assertThat(points.findOpenForBooking(Instant.parse("2027-07-01T05:00:00Z"))).extracting(DonationPoint::getId)
                .doesNotContain(drive.getId());
        assertThat(closedFixed.getStatus()).isEqualTo(PointStatus.CLOSED);
    }

    @Test
    void findOpenForBookingPagesByNameThenId() {
        for (String name : List.of("C", "A", "B", "D")) {
            points.save(fixedPoint(name));
        }
        DonationPoint closed = fixedPoint("A0");
        closed.close();
        points.save(closed);
        Instant at = Instant.parse("2027-06-01T12:00:00Z");

        assertThat(points.findOpenForBooking(at, 3, 0)).extracting(DonationPoint::getName).containsExactly("A", "B", "C");
        assertThat(points.findOpenForBooking(at, 3, 3)).extracting(DonationPoint::getName).containsExactly("D");
        assertThat(points.findOpenForBooking(at, 3, 6)).isEmpty();
    }
}
