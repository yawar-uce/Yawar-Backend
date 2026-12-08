package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.util.List;

/** Correction requests of confirmed blood types. */
public interface BloodTypeCorrections {

    /** Opens a request unless the donor already has an open one. */
    void open(DonorId donor, Instant at);

    /** Closes the open request of the donor, if any. */
    void resolve(DonorId donor, UserId staff, Instant at);

    /** Open requests, oldest first. */
    List<Pending> findOpen(int limit);

    /** Every request of the donor, open or answered, oldest first. */
    List<Request> findByDonor(DonorId donor);

    record Pending(DonorId donor, Instant requestedAt) {
    }

    /** {@code resolvedAt} is null while the request is open. */
    record Request(Instant requestedAt, Instant resolvedAt) {
    }
}
