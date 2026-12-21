package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.distribution.application.DistributionSettings;
import ec.yawar.distribution.application.PriorityDispatcher;
import ec.yawar.distribution.domain.BloodType;
import ec.yawar.distribution.domain.Component;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.IdempotencyKeyReusedException;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.UnitsOrder;
import ec.yawar.distribution.infrastructure.scheduling.PriorityDispatchJob;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * A new request waits its turn; the dispatcher writes {@code inventory.reserve} to the outbox by priority, with a
 * limit of reservations in flight (3 in the profile {@code it}) because the queue of ms-inventory is FIFO.
 */
class PriorityDispatcherIT extends AbstractDistributionIT {

    @Autowired PriorityDispatcher dispatcher;
    @Autowired DistributionSettings settings;

    /** The requests whose reserve was written, in the order in which the relay publishes them. */
    private List<UUID> asked() {
        return outbox("inventory.reserve").stream()
                .map(payload -> UUID.fromString(payload.path("requestId").asString())).toList();
    }

    /** ms-inventory answered one reservation: its place in flight is free. */
    private void answered(UUID request) {
        jdbc.sql("UPDATE distribution_request SET status = 'REJECTED', pending_step = NULL, step_message_id = NULL "
                + "WHERE id = ?").param(request).update();
    }

    @Test
    void aNewRequestWaitsAndNothingIsSentUntilTheDispatcherRuns() {
        UUID request = create("quito-hcam", Priority.ROUTINE);

        assertThat(row(request)).containsEntry("status", "PENDING").containsEntry("pending_step", null);
        assertThat(outbox("inventory.reserve")).isEmpty();
        assertThat(history(request)).containsExactly("null>PENDING:null");

        assertThat(dispatchJob.run().sent()).isEqualTo(1);

        JsonNode payload = outbox("inventory.reserve").getFirst();
        assertThat(new HashSet<>(payload.propertyNames()))
                .isEqualTo(Set.of("reservationId", "requestId", "bloodType", "component", "quantity"));
        assertThat(payload.path("requestId").asString()).isEqualTo(request.toString());
        assertThat(payload.path("bloodType").asString()).isEqualTo("O_NEG");
        assertThat(payload.path("component").asString()).isEqualTo("RBC");
        assertThat(payload.path("quantity").asInt()).isEqualTo(2);
        assertThat(row(request)).containsEntry("status", "PENDING").containsEntry("pending_step", "RESERVE")
                .containsEntry("attempts", 1)
                .containsEntry("reservation_id", UUID.fromString(payload.path("reservationId").asString()));
        assertThat(jdbc.sql("SELECT exchange, routing_key, aggregate_id FROM outbox").query().singleRow())
                .containsEntry("exchange", COMMANDS).containsEntry("routing_key", "inventory.reserve")
                .containsEntry("aggregate_id", payload.path("reservationId").asString());
        assertThat(dispatchJob.run().sent()).as("a second run finds nothing new").isZero();
    }

    @Test
    void theOrderIsEmergencyUrgentRoutineAndThenAge() {
        UUID routine = create("quito-hcam", Priority.ROUTINE);
        moveClockTo(NOW.plusSeconds(1));
        UUID urgentOld = create("quito-hcam", Priority.URGENT);
        moveClockTo(NOW.plusSeconds(2));
        UUID urgentNew = create("guayaquil-htmc", Priority.URGENT);
        moveClockTo(NOW.plusSeconds(3));
        UUID emergency = create("quito-hcam", Priority.EMERGENCY);

        dispatchJob.run();
        assertThat(asked()).containsExactly(emergency, urgentOld, urgentNew);

        answered(emergency);
        dispatchJob.run();
        assertThat(asked()).containsExactly(emergency, urgentOld, urgentNew, routine);
    }

    @Test
    void aRequestThatWaitsGoesUpOneLevelPerAgingStep() {
        UUID routine = create("quito-hcam", Priority.ROUTINE);
        moveClockTo(NOW.plus(settings.agingStep().multipliedBy(2)));
        UUID emergency = create("quito-hcam", Priority.EMERGENCY);
        UUID urgent = create("quito-hcam", Priority.URGENT);

        dispatchJob.run();

        assertThat(asked()).containsExactly(routine, emergency, urgent);
    }

    @Test
    void thereAreNeverMoreReservationsInFlightThanTheLimit() {
        assertThat(settings.maxInFlight()).isEqualTo(3);
        List<UUID> requests = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            moveClockTo(NOW.plusSeconds(i));
            requests.add(create("quito-hcam", Priority.ROUTINE));
        }

        assertThat(dispatchJob.run().sent()).isEqualTo(3);
        assertThat(dispatchJob.run().sent()).as("the queue of ms-inventory is full for us").isZero();
        answered(requests.getFirst());
        assertThat(dispatchJob.run().sent()).as("one answer frees one place").isEqualTo(1);
        assertThat(asked()).containsExactlyElementsOf(requests.subList(0, 4));
    }

    @Test
    void twoInstancesAtOnceNeverSendAReservationTwice() throws Exception {
        for (int round = 0; round < 10; round++) {
            resetStateAndClock();
            for (int i = 0; i < 6; i++) {
                create("quito-hcam", Priority.values()[i % 3]);
            }
            // The job: the advisory lock lets one instance run.
            List<PriorityDispatchJob.Result> results = atOnce(dispatchJob::run, dispatchJob::run);
            assertThat(results.stream().mapToInt(PriorityDispatchJob.Result::sent).sum()).isEqualTo(3);
            assertThat(asked()).doesNotHaveDuplicates().hasSize(3);
        }
    }

    @Test
    void evenWithoutTheLockTheRowsKeepTwoInstancesApart() throws Exception {
        for (int round = 0; round < 10; round++) {
            resetStateAndClock();
            create("quito-hcam", Priority.URGENT);
            atOnce(dispatcher::dispatchNext, dispatcher::dispatchNext);
            assertThat(asked()).hasSize(1);
        }
    }

    @Test
    void theSameIdempotencyKeyCreatesOneRequestEvenAtOnce() throws Exception {
        UnitsOrder order = new UnitsOrder(BloodType.O_NEG, Component.RBC, 2, Priority.URGENT);
        HospitalCode quito = new HospitalCode("quito-hcam");
        Callable<UUID> create = () -> requests.create(order, quito, "one-key-of-a-client").id();

        List<UUID> ids = atOnce(create, create, create, create);

        assertThat(new HashSet<>(ids)).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM distribution_request").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM request_status_history").query(Long.class).single()).isEqualTo(1);
        assertThatThrownBy(() -> requests.create(new UnitsOrder(BloodType.O_NEG, Component.RBC, 3, Priority.URGENT),
                quito, "one-key-of-a-client")).isInstanceOf(IdempotencyKeyReusedException.class);
        assertThat(requests.create(order, new HospitalCode("guayaquil-htmc"), "one-key-of-a-client").id())
                .as("keys are separate for each hospital").isNotIn(ids);
    }

    @SafeVarargs
    private static <T> List<T> atOnce(Callable<T>... instances) throws Exception {
        CyclicBarrier start = new CyclicBarrier(instances.length);
        try (ExecutorService pool = Executors.newFixedThreadPool(instances.length)) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> instance : instances) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return instance.call();
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(PATIENCE.toSeconds(), TimeUnit.SECONDS));
            }
            return results;
        }
    }
}
