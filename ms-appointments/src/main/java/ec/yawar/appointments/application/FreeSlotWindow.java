package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.Slot;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** The days of free slots shown with a point: from now until the end of the local day {@code days - 1} ahead. */
@Component
class FreeSlotWindow {

    private final SlotRepository slots;
    private final Clock clock;
    private final int days;

    FreeSlotWindow(SlotRepository slots, Clock clock,
            @Value("${yawar.appointments.points.list-days:7}") int days) {
        if (days <= 0) {
            throw new IllegalArgumentException("yawar.appointments.points.list-days must be positive");
        }
        this.slots = slots;
        this.clock = clock;
        this.days = days;
    }

    Instant from() {
        return clock.instant();
    }

    Instant to() {
        return clock.instant().atZone(DonationPoint.ZONE).toLocalDate().plusDays(days)
                .atStartOfDay(DonationPoint.ZONE).toInstant();
    }

    /** One query for all the points; a closed point is never offered, so it gets no slots. */
    Map<PointId, List<Slot>> freeSlotsOf(Collection<DonationPoint> points) {
        List<PointId> open = points.stream().filter(p -> !p.isClosed()).map(DonationPoint::getId).toList();
        return open.isEmpty() ? Map.of() : slots.findFreeForPoints(open, from(), to());
    }

    PointView view(DonationPoint point) {
        return new PointView(point, freeSlotsOf(List.of(point)).getOrDefault(point.getId(), List.of()));
    }
}
