package ec.yawar.appointments.domain;

import static ec.yawar.appointments.domain.PointFixtures.QUITO;
import static ec.yawar.appointments.domain.PointFixtures.mondayMorning;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** YAW-238 scenarios at domain level. */
class DonationPointTest {

    private static final Instant JUN_10 = Instant.parse("2027-06-10T15:00:00Z");
    private static final LocalDate FROM = LocalDate.of(2027, 6, 15);
    private static final LocalDate TO = LocalDate.of(2027, 6, 30);

    @Test
    void sc1_fixedAndCurrentTemporaryPointsAreOfferedWithTheirType() {
        DonationPoint fixed = PointFixtures.fixed();
        DonationPoint drive = PointFixtures.temporary(FROM, TO);

        assertThat(fixed.getType()).isEqualTo(PointType.FIXED);
        assertThat(drive.getType()).isEqualTo(PointType.TEMPORARY);
        assertThat(drive.getValidFrom()).isEqualTo(FROM);
        assertThat(drive.getValidTo()).isEqualTo(TO);
        assertThat(fixed.isOpenForBooking(Instant.parse("2027-06-20T15:00:00Z"))).isTrue();
        assertThat(drive.isOpenForBooking(Instant.parse("2027-06-20T15:00:00Z"))).isTrue();
    }

    @Test
    void sc1_temporaryPointIsOfferedInAdvanceAndUntilTheEndOfItsLastDay() {
        DonationPoint drive = PointFixtures.temporary(FROM, TO);

        assertThat(drive.isOpenForBooking(JUN_10)).isTrue(); // before validFrom: bookable in advance
        assertThat(drive.isOpenForBooking(Instant.parse("2027-07-01T04:59:59Z"))).isTrue(); // 23:59:59 on the 30th
    }

    @Test
    void sc1_endedTemporaryPointIsNotOffered() {
        DonationPoint drive = PointFixtures.temporary(FROM, TO);

        assertThat(drive.isOpenForBooking(Instant.parse("2027-07-01T05:00:00Z"))).isFalse(); // 00:00 on Jul 1
        assertThat(drive.isOpenForBooking(Instant.parse("2027-08-01T05:00:00Z"))).isFalse();
    }

    @Test
    void sc2_invalidPointsAreRejected() {
        List<PointSchedule> ok = List.of(mondayMorning());
        LocalDate d = LocalDate.of(2027, 6, 1);
        List<PointSchedule> withNull = new ArrayList<>();
        withNull.add(null);

        assertThatThrownBy(() -> DonationPoint.create(PointType.FIXED, " ", "a", QUITO, null, null, ok))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("name");
        assertThatThrownBy(() -> DonationPoint.create(PointType.FIXED, "n", null, QUITO, null, null, ok))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("address");
        assertThatThrownBy(() -> DonationPoint.create(PointType.TEMPORARY, "n", "a", QUITO, null, null, ok))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("validity window");
        assertThatThrownBy(() -> DonationPoint.create(PointType.TEMPORARY, "n", "a", QUITO, d, d.minusDays(1), ok))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("validity window");
        assertThatThrownBy(() -> DonationPoint.create(PointType.FIXED, "n", "a", QUITO, null, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("schedule");
        assertThatThrownBy(() -> DonationPoint.create(PointType.FIXED, "n", "a", QUITO, null, null, withNull))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("null");
        assertThatThrownBy(() -> DonationPoint.create(PointType.FIXED, "n", "a", QUITO, null, null,
                List.of(mondayMorning(), mondayMorning())))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("overlap");
        assertThatThrownBy(() -> new Location(95, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sc2_fixedPointRejectsValidityDates() {
        assertThatThrownBy(() -> DonationPoint.create(PointType.FIXED, "n", "a", QUITO, FROM, null,
                List.of(mondayMorning()))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fixed point has no validity window");
        assertThatThrownBy(() -> DonationPoint.create(PointType.FIXED, "n", "a", QUITO, null, TO,
                List.of(mondayMorning()))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sc3_closedPointIsNeverOffered() {
        DonationPoint point = PointFixtures.fixed();
        DonationPoint drive = PointFixtures.temporary(FROM, TO);

        point.close();
        drive.close();

        assertThat(point.isClosed()).isTrue();
        assertThat(point.isOpenForBooking(JUN_10)).isFalse();
        assertThat(drive.isOpenForBooking(JUN_10)).isFalse();
    }

    @Test
    void sc3_closeReportsTheChangeOnlyOnce() {
        DonationPoint point = PointFixtures.fixed();

        assertThat(point.close()).isTrue();
        assertThat(point.close()).isFalse();
        assertThat(point.getStatus()).isEqualTo(PointStatus.CLOSED);
    }

    @Test
    void sc3_closedPointCannotBeEdited() {
        DonationPoint point = PointFixtures.fixed();
        point.close();

        assertThatThrownBy(() -> point.update("n", "a", QUITO, null, null, List.of(mondayMorning())))
                .isInstanceOf(PointClosedException.class);
    }

    @Test
    void updateReplacesEditableData() {
        DonationPoint point = PointFixtures.fixed();

        point.update("  New name ", "New address", QUITO, null, null, List.of(mondayMorning()));

        assertThat(point.getName()).isEqualTo("New name");
        assertThat(point.getAddress()).isEqualTo("New address");
        assertThat(point.getType()).isEqualTo(PointType.FIXED);
    }

    @Test
    void updateOfATemporaryPointRevalidatesTheWindow() {
        DonationPoint drive = PointFixtures.temporary(FROM, TO);

        assertThatThrownBy(() -> drive.update("n", "a", QUITO, null, null, List.of(mondayMorning())))
                .hasMessageContaining("validity window");
        assertThatThrownBy(() -> drive.update("n", "a", QUITO, TO, FROM, List.of(mondayMorning())))
                .hasMessageContaining("validity window");
        assertThat(drive.getValidFrom()).isEqualTo(FROM);

        drive.update("n", "a", QUITO, FROM, TO.plusDays(5), List.of(mondayMorning()));
        assertThat(drive.getValidTo()).isEqualTo(TO.plusDays(5));
    }

    @Test
    void failedUpdateLeavesThePointUnchanged() {
        DonationPoint point = PointFixtures.fixed();

        assertThatThrownBy(() -> point.update("", "a", QUITO, null, null, List.of(mondayMorning())))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(point.getName()).isEqualTo("Cruz Roja Quito");
    }

    @Test
    void restoreRejectsInvalidStoredData() {
        PointId id = PointId.newId();

        assertThatThrownBy(() -> DonationPoint.restore(id, PointType.TEMPORARY, "n", "a", QUITO, null, null,
                List.of(mondayMorning()), PointStatus.ACTIVE, 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DonationPoint.restore(id, PointType.FIXED, "", "a", QUITO, null, null,
                List.of(mondayMorning()), PointStatus.ACTIVE, 3)).isInstanceOf(IllegalArgumentException.class);

        DonationPoint ok = DonationPoint.restore(id, PointType.FIXED, "n", "a", QUITO, null, null,
                List.of(mondayMorning()), PointStatus.CLOSED, 3);
        assertThat(ok.getVersion()).isEqualTo(3);
        assertThat(ok.isClosed()).isTrue();
    }
}
