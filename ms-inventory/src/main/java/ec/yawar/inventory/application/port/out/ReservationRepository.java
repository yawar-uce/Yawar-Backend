package ec.yawar.inventory.application.port.out;

import ec.yawar.inventory.domain.Reservation;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Store of the reservations; the primary key (the id ms-distribution chose) deduplicates the commands. */
public interface ReservationRepository {

    /** Stores a new reservation and returns it with its stored version. */
    Reservation insert(Reservation reservation);

    /** Writes the state of an existing reservation and returns it with its new version. */
    Reservation save(Reservation reservation);

    /** The reservation with its row locked ({@code FOR UPDATE}, waits). */
    Optional<Reservation> findByIdForUpdate(UUID id);

    /** Up to {@code limit} CONFIRMED reservations past their time to live, locked with {@code SKIP LOCKED}. */
    List<Reservation> lockExpired(Instant now, int limit);
}
