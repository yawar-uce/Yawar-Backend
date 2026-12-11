package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.application.AppointmentView;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.DonorId;
import java.util.List;
import java.util.Optional;

/**
 * Read side of the donor's own appointments (join with the point, one query, no N+1). Every method filters on the
 * donor, so another donor's appointment is indistinguishable from a missing one (T01). Plain reads, no locks.
 */
public interface AppointmentReadRepository {

    /**
     * The donor's appointments, newest slot first (start descending, then id), {@code limit} rows from {@code offset}.
     */
    List<AppointmentView> findByDonor(DonorId donorId, int limit, long offset);

    /** One appointment of the donor; empty when it does not exist or belongs to someone else. */
    Optional<AppointmentView> findByIdAndDonor(AppointmentId id, DonorId donorId);
}
