package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.inventory.application.ReservationService;
import ec.yawar.inventory.application.ReservationService.ReserveRequest;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.Reservation;
import ec.yawar.inventory.domain.Reservation.Status;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * Concurrent reservations against a real PostgreSQL (YAW-DOC-07 §10.8, V-04): {@code FOR UPDATE SKIP LOCKED} makes
 * parallel reservations take different units, and a reservation holds all its units or none. The threads start
 * together behind a latch; where one particular interleaving is needed, a plain JDBC connection holds the row lock, so
 * nothing depends on timing.
 */
class ReservationConcurrencyIT extends AbstractInventoryIT {

    private static final UUID BANK = UUID.randomUUID();

    @Autowired ReservationService reservations;
    @Autowired DataSource dataSource;

    private static ReserveRequest request(int quantity) {
        return new ReserveRequest(UUID.randomUUID(), UUID.randomUUID(), null, BloodType.O_NEG, Component.RBC,
                quantity);
    }

    /** Runs every request on its own thread, all released at the same instant. */
    private List<Reservation> reserveAtOnce(List<ReserveRequest> requests) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(requests.size());
        try {
            CountDownLatch ready = new CountDownLatch(requests.size());
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Reservation>> futures = new ArrayList<>();
            for (ReserveRequest request : requests) {
                Callable<Reservation> call = () -> {
                    ready.countDown();
                    go.await();
                    return reservations.reserve(request);
                };
                futures.add(pool.submit(call));
            }
            assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<Reservation> results = new ArrayList<>();
            for (Future<Reservation> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    /** Every unit id that any {@code inventory.units.reserved} event names, with repetitions. */
    private List<String> unitIdsInReservedEvents() {
        List<String> ids = new ArrayList<>();
        for (JsonNode event : outbox("inventory.units.reserved")) {
            event.get("units").forEach(unit -> ids.add(unit.get("unitId").asString()));
        }
        return ids;
    }

    @Test
    void twentyConcurrentReservationsOnTenUnitsNeverShareAUnit() throws Exception {
        for (int i = 1; i <= 10; i++) {
            available(BloodType.O_NEG, Component.RBC, BANK, i);
        }
        List<ReserveRequest> requests = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            requests.add(request(1));
        }

        List<Reservation> results = reserveAtOnce(requests);

        assertThat(results).filteredOn(r -> r.status() == Status.CONFIRMED).hasSize(10);
        assertThat(results).filteredOn(r -> r.status() == Status.REJECTED).hasSize(10);
        // Every unit is held by exactly one confirmed reservation, and every confirmed reservation holds one unit.
        assertThat(jdbc.sql("SELECT count(*) FROM blood_unit WHERE status = 'RESERVED'").query(Long.class).single())
                .isEqualTo(10);
        assertThat(jdbc.sql("SELECT count(DISTINCT reservation_id) FROM blood_unit WHERE status = 'RESERVED'")
                .query(Long.class).single()).isEqualTo(10);
        for (Reservation confirmed : results.stream().filter(r -> r.status() == Status.CONFIRMED).toList()) {
            assertThat(unitsOf(confirmed.id())).hasSize(1);
        }
        // No unit was announced to two sagas.
        List<String> announced = unitIdsInReservedEvents();
        assertThat(announced).hasSize(10).doesNotHaveDuplicates();
        // Each unit was written exactly once (@Version went from 0 to 1): nobody overwrote anybody.
        assertThat(jdbc.sql("SELECT count(*) FROM blood_unit WHERE version <> 1").query(Long.class).single())
                .isZero();
        assertThat(outboxCount("inventory.reservation.rejected")).isEqualTo(10);
    }

    @Test
    void twoSimultaneousReservationsThatDoNotBothFitAreOneConfirmedAndOneRejected() throws Exception {
        for (int i = 1; i <= 5; i++) {
            available(BloodType.O_NEG, Component.RBC, BANK, i);
        }

        List<Reservation> results = reserveAtOnce(List.of(request(3), request(3)));

        assertThat(results).extracting(Reservation::status)
                .containsExactlyInAnyOrder(Status.CONFIRMED, Status.REJECTED);
        // All or nothing: three units reserved by the winner, two untouched; never 3 + 2.
        Reservation winner = results.stream().filter(r -> r.status() == Status.CONFIRMED).findFirst().orElseThrow();
        assertThat(unitsOf(winner.id())).hasSize(3);
        assertThat(jdbc.sql("SELECT count(*) FROM blood_unit WHERE status = 'AVAILABLE' AND version = 0")
                .query(Long.class).single()).isEqualTo(2);
        assertThat(unitIdsInReservedEvents()).hasSize(3).doesNotHaveDuplicates();
    }

    @Test
    void manyReservationsThatAllFitTakeDisjointUnits() throws Exception {
        for (int i = 1; i <= 12; i++) {
            available(BloodType.O_NEG, Component.RBC, BANK, i);
        }

        // Four reservations of three. With SKIP LOCKED one of them may see fewer than three free rows for an
        // instant and be rejected (pessimistic by design); what can never happen is a unit in two reservations.
        List<Reservation> results = reserveAtOnce(List.of(request(3), request(3), request(3), request(3)));

        Set<UUID> taken = new HashSet<>();
        for (Reservation reservation : results) {
            if (reservation.status() == Status.CONFIRMED) {
                List<UUID> units = unitsOf(reservation.id());
                assertThat(units).hasSize(3);
                assertThat(taken).doesNotContainAnyElementsOf(units);
                taken.addAll(units);
            } else {
                assertThat(unitsOf(reservation.id())).isEmpty();
            }
        }
        assertThat(taken).isNotEmpty();
        assertThat(unitIdsInReservedEvents()).hasSize(taken.size()).doesNotHaveDuplicates();
    }

    @Test
    void aUnitLockedByAnotherTransactionIsSkippedNotWaitedFor() throws Exception {
        UUID first = available(BloodType.O_NEG, Component.RBC, BANK, 1);
        UUID second = available(BloodType.O_NEG, Component.RBC, BANK, 2);

        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement lock = other.prepareStatement("SELECT id FROM blood_unit WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, first);
                lock.executeQuery();
            }
            // The first unit in FEFO order is held: the reservation takes the next one at once.
            Reservation one = reservations.reserve(request(1));
            assertThat(one.status()).isEqualTo(Status.CONFIRMED);
            assertThat(unitsOf(one.id())).containsExactly(second);
            // Nothing else is free while the lock is held: all or nothing means rejected, not blocked.
            assertThat(reservations.reserve(request(1)).status()).isEqualTo(Status.REJECTED);
            other.rollback();
        }

        assertThat(unitStatus(first)).isEqualTo("AVAILABLE");
        assertThat(reservations.reserve(request(1)).status()).isEqualTo(Status.CONFIRMED);
    }
}
