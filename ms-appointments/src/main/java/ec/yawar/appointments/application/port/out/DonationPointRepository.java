package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface DonationPointRepository {

    Optional<DonationPoint> findById(PointId id);

    /**
     * Like {@link #findById} but takes a shared row lock ({@code FOR SHARE}) held until the surrounding transaction
     * ends, so an edit of the point (its UPDATE) waits for the caller, and a caller that starts after an edit
     * committed waits for it and reads the new data. Must run inside a transaction.
     */
    Optional<DonationPoint> findByIdForShare(PointId id);

    /**
     * Points a donor may see at {@code at}: ACTIVE and, when temporary, not past its validity end date. The SQL must
     * mirror {@code DonationPoint.isOpenForBooking}; the adapter test must cover the window boundaries.
     */
    List<DonationPoint> findOpenForBooking(Instant at);

    /**
     * One page of {@link #findOpenForBooking(Instant)}, ordered by name then id. The caller asks for one row more than
     * the page size to know whether a next page exists.
     */
    List<DonationPoint> findOpenForBooking(Instant at, int limit, long offset);

    /** Ids of the points {@link #findOpenForBooking} would return, so callers can load and fail point by point. */
    List<PointId> findOpenForBookingIds(Instant at);

    /**
     * Inserts a new point or updates a stored one, replacing its schedules.
     *
     * @return the point with the version it now has
     * @throws StalePointVersionException when the stored version differs from the one of {@code point}
     */
    DonationPoint save(DonationPoint point);
}
