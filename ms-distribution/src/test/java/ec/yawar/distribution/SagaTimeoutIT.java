package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.infrastructure.scheduling.SagaTimeoutJob;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** A step without answer is given up after the timeout (5 min), counted from when its command left the outbox. */
class SagaTimeoutIT extends AbstractDistributionIT {

    @Autowired SagaTimeoutJob job;

    private UUID reserving() {
        UUID request = create("quito-hcam", Priority.URGENT);
        askReservation(request);
        return request;
    }

    /** The command of the pending step left the outbox that long ago. */
    private void leftAgo(UUID request, Duration ago) {
        await().atMost(PATIENCE).until(() -> jdbc.sql("SELECT published_at IS NOT NULL FROM outbox o "
                        + "JOIN distribution_request r ON r.step_message_id = o.id WHERE r.id = ?")
                .param(request).query(Boolean.class).single());
        jdbc.sql("UPDATE outbox SET published_at = now() - make_interval(secs => ?) "
                        + "WHERE id = (SELECT step_message_id FROM distribution_request WHERE id = ?)")
                .params(ago.toSeconds(), request).update();
    }

    @Test
    void aReservationWithoutAnswerIsRejectedAndReleasedOnce() {
        UUID late = reserving();
        UUID recent = reserving();
        leftAgo(late, Duration.ofMinutes(6));
        leftAgo(recent, Duration.ofMinutes(4));

        assertThat(job.run().timedOut()).isEqualTo(1);

        assertThat(row(late)).containsEntry("status", "REJECTED").containsEntry("status_reason", "SAGA_TIMEOUT");
        assertThat(history(late)).last().isEqualTo("PENDING>REJECTED:SAGA_TIMEOUT");
        assertThat(outbox("inventory.release")).singleElement().satisfies(payload -> assertThat(
                payload.path("reservationId").asString()).isEqualTo(row(late).get("reservation_id").toString()));
        assertThat(row(recent)).containsEntry("status", "PENDING").containsEntry("pending_step", "RESERVE");
        assertThat(job.run().timedOut()).as("a second run finds nothing left").isZero();
    }

    @Test
    void theTimeBeforeTheCommandLeavesDoesNotCount() {
        UUID request = reserving();
        // Created and written to the outbox hours ago, but the broker was down: it has not left.
        jdbc.sql("UPDATE outbox SET published_at = NULL, next_attempt_at = now() + interval '1 hour', "
                + "created_at = now() - interval '5 hours'").update();
        moveClockTo(NOW.plus(Duration.ofHours(5)));

        assertThat(job.run().timedOut()).isZero();
        assertThat(row(request)).containsEntry("status", "PENDING").containsEntry("pending_step", "RESERVE");
    }

    @Test
    void aRequestThatWaitsItsTurnNeverTimesOut() {
        UUID request = create("quito-hcam", Priority.ROUTINE);
        moveClockTo(NOW.plus(Duration.ofHours(5)));

        assertThat(job.run().timedOut()).isZero();
        assertThat(statusOf(request)).isEqualTo("PENDING");
    }

    @Test
    void aDispatchWithoutAnswerIsRejectedAndComesBackIfTheUnitsHadLeft() {
        UUID request = reserving();
        UUID reservation = (UUID) row(request).get("reservation_id");
        deliver(unitsReserved(request, reservation, 2));
        requests.dispatch(request, version(request));
        leftAgo(request, Duration.ofMinutes(6));

        job.run();
        assertThat(statusOf(request)).isEqualTo("REJECTED");
        assertThat(outbox("inventory.release")).hasSize(1);

        deliver(unitsEvent("inventory.dispatch.confirmed", request, reservation));
        assertThat(row(request)).containsEntry("status", "DISPATCHED")
                .containsEntry("status_reason", "UNITS_ALREADY_LEFT");
    }

    @Test
    void aDeliveryWithoutAnswerCanBeConfirmedAgain() {
        UUID request = reserving();
        UUID reservation = (UUID) row(request).get("reservation_id");
        deliver(unitsReserved(request, reservation, 2));
        requests.dispatch(request, version(request));
        deliver(unitsEvent("inventory.dispatch.confirmed", request, reservation));
        requests.deliver(request, version(request));
        leftAgo(request, Duration.ofMinutes(6));

        assertThat(job.run().timedOut()).isEqualTo(1);

        assertThat(row(request)).containsEntry("status", "DISPATCHED").containsEntry("pending_step", null);
        assertThat(outbox("inventory.release")).isEmpty();
        requests.deliver(request, version(request));
        assertThat(outbox("inventory.deliver")).hasSize(2);
    }

    @Test
    void twoInstancesAtOnceGiveUpEachRequestOnce() throws Exception {
        List<UUID> late = List.of(reserving(), reserving(), reserving());
        for (UUID request : late) {
            leftAgo(request, Duration.ofMinutes(6));
        }

        List<SagaTimeoutJob.Result> results = atOnce(job::run, job::run);

        assertThat(results.stream().mapToInt(SagaTimeoutJob.Result::timedOut).sum()).isEqualTo(3);
        assertThat(outbox("inventory.release")).hasSize(3);
        assertThat(late).allSatisfy(request -> assertThat(statusOf(request)).isEqualTo("REJECTED"));
    }
}
