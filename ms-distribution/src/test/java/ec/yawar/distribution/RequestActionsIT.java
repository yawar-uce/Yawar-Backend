package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.distribution.application.RequestNotFoundException;
import ec.yawar.distribution.application.StaleRequestVersionException;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.InvalidRequestTransitionException;
import ec.yawar.distribution.domain.Priority;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What people do with a stored request: the change, its command and its history are one transaction. */
class RequestActionsIT extends AbstractDistributionIT {

    private static final HospitalCode QUITO = new HospitalCode("quito-hcam");
    private static final HospitalCode GUAYAQUIL = new HospitalCode("guayaquil-htmc");

    private UUID reserved() {
        UUID request = create("quito-hcam", Priority.URGENT);
        deliver(unitsReserved(request, askReservation(request), 2));
        return request;
    }

    private long version(UUID request) {
        return (Long) row(request).get("version");
    }

    @Test
    void dispatchAndDeliverSendTheirCommandsAndWaitForTheAnswer() {
        UUID request = reserved();
        UUID reservation = (UUID) row(request).get("reservation_id");

        assertThat(requests.dispatch(request, version(request)).version()).isEqualTo(version(request));
        assertThat(row(request)).containsEntry("status", "RESERVED").containsEntry("pending_step", "DISPATCH");
        assertThat(outbox("inventory.dispatch")).singleElement().satisfies(payload -> {
            assertThat(payload.propertyNames()).containsExactly("reservationId");
            assertThat(payload.path("reservationId").asString()).isEqualTo(reservation.toString());
        });

        deliver(unitsEvent("inventory.dispatch.confirmed", request, reservation));
        requests.deliver(request, version(request));
        assertThat(row(request)).containsEntry("status", "DISPATCHED").containsEntry("pending_step", "DELIVER");
        assertThat(outbox("inventory.deliver")).hasSize(1);
        deliver(unitsEvent("inventory.units.delivered", request, reservation));
        assertThat(statusOf(request)).isEqualTo("DELIVERED");
    }

    @Test
    void cancelReleasesTheUnitsAndForgetsThem() {
        UUID request = reserved();

        requests.cancel(request, QUITO, version(request));

        assertThat(row(request)).containsEntry("status", "CANCELLED")
                .containsEntry("status_reason", "CANCELLED_BY_HOSPITAL");
        assertThat(outbox("inventory.release")).singleElement().satisfies(payload -> assertThat(
                payload.path("reservationId").asString()).isEqualTo(row(request).get("reservation_id").toString()));
        assertThat(jdbc.sql("SELECT count(*) FROM request_unit").query(Long.class).single()).isZero();
        assertThat(history(request)).last().isEqualTo("RESERVED>CANCELLED:CANCELLED_BY_HOSPITAL");
    }

    @Test
    void anotherHospitalCannotCancelItAndAnUnknownIdIsTheSame() {
        UUID request = reserved();

        assertThatThrownBy(() -> requests.cancel(request, GUAYAQUIL, version(request)))
                .isInstanceOf(RequestNotFoundException.class);
        assertThatThrownBy(() -> requests.dispatch(UUID.randomUUID(), 0)).isInstanceOf(RequestNotFoundException.class);
        assertThat(statusOf(request)).isEqualTo("RESERVED");
    }

    @Test
    void aVersionThatIsNotTheCurrentOneChangesNothing() {
        UUID request = reserved();
        long old = version(request) - 1;

        assertThatThrownBy(() -> requests.cancel(request, QUITO, old)).isInstanceOf(StaleRequestVersionException.class);
        assertThatThrownBy(() -> requests.dispatch(request, old)).isInstanceOf(StaleRequestVersionException.class);

        assertThat(statusOf(request)).isEqualTo("RESERVED");
        assertThat(outbox("inventory.release")).isEmpty();
        assertThat(outbox("inventory.dispatch")).isEmpty();
    }

    @Test
    void aRefusedChangeSendsNothing() {
        UUID request = create("quito-hcam", Priority.URGENT);

        assertThatThrownBy(() -> requests.dispatch(request, 0)).isInstanceOf(InvalidRequestTransitionException.class);
        assertThatThrownBy(() -> requests.deliver(request, 0)).isInstanceOf(InvalidRequestTransitionException.class);

        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single()).isZero();
    }
}
