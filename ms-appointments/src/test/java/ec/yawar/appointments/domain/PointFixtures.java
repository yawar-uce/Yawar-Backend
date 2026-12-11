package ec.yawar.appointments.domain;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

final class PointFixtures {

    static final Location QUITO = new Location(-0.2, -78.5);

    private PointFixtures() {
    }

    static PointSchedule mondayMorning() {
        return new PointSchedule(DayOfWeek.MONDAY, LocalTime.of(8, 0), LocalTime.of(12, 0), 30, 4);
    }

    static DonationPoint fixed() {
        return DonationPoint.create(PointType.FIXED, "Cruz Roja Quito", "Av. Colombia", QUITO, null, null,
                List.of(mondayMorning()));
    }

    static DonationPoint temporary(LocalDate from, LocalDate to) {
        return DonationPoint.create(PointType.TEMPORARY, "UCE drive", "Campus", QUITO, from, to,
                List.of(mondayMorning()));
    }
}
