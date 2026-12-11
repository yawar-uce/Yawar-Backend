package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface DonationPointRepository {

    Optional<DonationPoint> findById(PointId id);

    /**
     * Points a donor may see at {@code at}: ACTIVE and, when temporary, not past its validity end date. The SQL must
     * mirror {@code DonationPoint.isOpenForBooking}; the adapter test must cover the window boundaries.
     */
    List<DonationPoint> findOpenForBooking(Instant at);

    /** Inserts or updates; an update with a stale {@code version} fails (optimistic locking, If-Match -> 412). */
    DonationPoint save(DonationPoint point);
}
