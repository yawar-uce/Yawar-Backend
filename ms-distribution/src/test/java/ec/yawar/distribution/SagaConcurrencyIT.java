package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.distribution.application.StaleRequestVersionException;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.platform.envelope.Envelope;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/** Two people, or a person and an answer of ms-inventory, change one request at the same instant. */
class SagaConcurrencyIT extends AbstractDistributionIT {

    private static final int ROUNDS = 20;
    private static final HospitalCode QUITO = new HospitalCode("quito-hcam");

    private UUID reserved() {
        UUID request = create("quito-hcam", Priority.URGENT);
        deliver(unitsReserved(request, askReservation(request), 2));
        return request;
    }

    /** "ok", or the simple name of the exception. */
    private static Callable<String> outcome(Runnable change) {
        return () -> {
            try {
                change.run();
                return "ok";
            } catch (RuntimeException e) {
                return e.getClass().getSimpleName();
            }
        };
    }

    @Test
    void twoCancellationsAtOnce_oneWinsAndTheUnitsAreReleasedOnce() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            resetStateAndClock();
            UUID request = reserved();
            long version = version(request);
            Callable<String> cancel = outcome(() -> requests.cancel(request, QUITO, version));

            List<String> outcomes = atOnce(cancel, cancel);

            assertThat(outcomes).containsExactlyInAnyOrder("ok",
                    StaleRequestVersionException.class.getSimpleName());
            assertThat(outbox("inventory.release")).hasSize(1);
            assertThat(history(request)).hasSize(3);
        }
    }

    @Test
    void dispatchAndCancelAtOnce_exactlyOneHappens() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            resetStateAndClock();
            UUID request = reserved();
            long version = version(request);

            List<String> outcomes = atOnce(outcome(() -> requests.dispatch(request, version)),
                    outcome(() -> requests.cancel(request, QUITO, version)));

            assertThat(outcomes).containsExactlyInAnyOrder("ok",
                    StaleRequestVersionException.class.getSimpleName());
            boolean dispatched = "ok".equals(outcomes.getFirst());
            assertThat(statusOf(request)).isEqualTo(dispatched ? "RESERVED" : "CANCELLED");
            assertThat(outbox("inventory.dispatch")).hasSize(dispatched ? 1 : 0);
            assertThat(outbox("inventory.release")).hasSize(dispatched ? 0 : 1);
        }
    }

    @Test
    void cancelWhileTheReservationArrives_theUnitsAreNeverKept() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            resetStateAndClock();
            UUID request = create("quito-hcam", Priority.URGENT);
            Envelope reserved = unitsReserved(request, askReservation(request), 2);
            long version = version(request);

            String cancelled = atOnce(outcome(() -> requests.cancel(request, QUITO, version)), () -> {
                publish(reserved);
                return "published";
            }).getFirst();
            awaitInbox(reserved);

            if ("ok".equals(cancelled)) {
                assertThat(statusOf(request)).isEqualTo("CANCELLED");
                assertThat(outbox("inventory.release")).hasSize(1);
            } else {
                assertThat(cancelled).isEqualTo(StaleRequestVersionException.class.getSimpleName());
                assertThat(statusOf(request)).isEqualTo("RESERVED");
                assertThat(outbox("inventory.release")).isEmpty();
            }
        }
    }
}
