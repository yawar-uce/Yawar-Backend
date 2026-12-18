package ec.yawar.inventory.application.port.out;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Store of the blood units. Every {@code lock…} method must run inside the caller's transaction: the rows stay locked
 * until it ends. The database arbitrates concurrency (P6): row locks for the moves, the version for lost updates.
 */
public interface BloodUnitRepository {

    /** Stores a new unit and returns it with its stored version. */
    BloodUnit insert(BloodUnit unit);

    /**
     * Writes the state of an existing unit and returns it with its new version.
     *
     * @throws StaleUnitVersionException the stored version is not {@code unit.version()}
     */
    BloodUnit save(BloodUnit unit);

    Optional<BloodUnit> findById(UUID id);

    /** The unit with its row locked ({@code FOR UPDATE}, waits). */
    Optional<BloodUnit> findByIdForUpdate(UUID id);

    /** A unit of that component already exists for the donation (a redelivered or re-sent donation event). */
    boolean existsForDonation(UUID donationId, Component component);

    /**
     * Up to {@code quantity} AVAILABLE, unexpired units of the type and component, the one that expires first first
     * (FEFO, RN-05), locked with {@code FOR UPDATE SKIP LOCKED}: rows another transaction holds are skipped, never
     * waited for, so two reservations in parallel take different units. Order {@code expires_at, id}.
     *
     * @param bankId only units of this site, or null for any site
     */
    List<BloodUnit> lockAvailableFefo(BloodType bloodType, Component component, UUID bankId, int quantity,
            Instant now);

    /** The units of a reservation, locked ({@code FOR UPDATE}) in id order. */
    List<BloodUnit> lockByReservation(UUID reservationId);

    /** The units kept in a fridge that are in one of the states, locked ({@code FOR UPDATE}) in id order. */
    List<BloodUnit> lockInFridge(UUID fridgeId, Set<UnitStatus> statuses);

    /**
     * Up to {@code limit} QUARANTINE or AVAILABLE units whose expiry is not after {@code now}, locked with
     * {@code FOR UPDATE SKIP LOCKED} (a unit somebody is working on is taken by the next run).
     */
    List<BloodUnit> lockExpired(Instant now, int limit);

    /** The version sent by the client, or held in memory, is not the stored one. */
    class StaleUnitVersionException extends RuntimeException {

        public static final String ERROR_CODE = "stale-unit";

        public StaleUnitVersionException() {
            super(ERROR_CODE);
        }
    }
}
