package ec.yawar.appointments.application;

import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.Slot;
import java.util.List;

/** A point with its free slots of the next days (empty for a closed point: it is not offered). */
public record PointView(DonationPoint point, List<Slot> freeSlots) {
}
