package ec.yawar.appointments.application;

import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.Location;
import ec.yawar.appointments.domain.PointSchedule;
import ec.yawar.appointments.domain.PointType;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;

final class PointUseCaseFixtures {

    /** Monday 2026-12-14 10:00 in Guayaquil (UTC-5). */
    static final Instant NOW = Instant.parse("2026-12-14T15:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private PointUseCaseFixtures() {
    }

    static PointData.ScheduleData mondays() {
        return new PointData.ScheduleData(DayOfWeek.MONDAY, LocalTime.of(8, 0), LocalTime.of(12, 0), 30, 4);
    }

    static PointData fixedData() {
        return new PointData(PointType.FIXED, "Cruz Roja Quito", "Av. Colombia", -0.2, -78.5, null, null,
                List.of(mondays()));
    }

    static DonationPoint fixedPoint() {
        return DonationPoint.create(PointType.FIXED, "Cruz Roja Quito", "Av. Colombia", new Location(-0.2, -78.5),
                null, null, List.of(new PointSchedule(DayOfWeek.MONDAY, LocalTime.of(8, 0), LocalTime.of(12, 0), 30, 4)));
    }
}
