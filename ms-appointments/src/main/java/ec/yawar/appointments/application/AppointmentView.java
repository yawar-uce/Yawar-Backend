package ec.yawar.appointments.application;

import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.SlotId;
import java.time.Instant;

/**
 * An appointment as the donor sees it: with the name and address of its point and the start of its slot, so a client
 * needs no second call. {@code slotId} is null only for a CANCELLED appointment whose slot row was deleted outside the
 * service: a point edit or close keeps every slot an appointment references.
 * {@code version} is the ETag. The donor id is not part of the view (the caller is the owner).
 */
public record AppointmentView(AppointmentId id, SlotId slotId, PointId pointId, String pointName,
        String pointAddress, Instant startsAt, AppointmentStatus status, CancelReason cancelReason, long version) {
}
