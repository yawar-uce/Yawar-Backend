package ec.yawar.distribution.application.port.out;

import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Stores requests with their units and history. Every method runs in the transaction of the caller. */
public interface RequestRepository {

    /** @return false when the hospital already used that key; nothing was stored then */
    boolean insert(DistributionRequest request, String idempotencyKey);

    Optional<DistributionRequest> findByIdempotencyKey(HospitalCode hospital, String idempotencyKey);

    /** Stores the new state and its history entries, and gives the request its new version. */
    void save(DistributionRequest request);

    Optional<DistributionRequest> findByIdForUpdate(UUID id);

    /** Locks the request whose last reservation is that one. */
    Optional<DistributionRequest> findByReservationForUpdate(UUID reservationId);

    /** Locks the oldest request of that priority that waits its turn; one locked by somebody else is skipped. */
    Optional<DistributionRequest> lockOldestWaiting(Priority priority);

    /** Locks requests whose command left the outbox at least {@code timeout} ago and has no answer. */
    List<DistributionRequest> lockOverdue(Duration timeout, int limit);

    /** Reservations asked for that ms-inventory has not answered. */
    int countReservationsInFlight();
}
