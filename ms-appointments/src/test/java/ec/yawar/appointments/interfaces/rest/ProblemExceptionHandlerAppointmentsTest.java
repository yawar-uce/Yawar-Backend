package ec.yawar.appointments.interfaces.rest;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.appointments.application.AppointmentNotFoundException;
import ec.yawar.appointments.application.BusyTryAgainException;
import ec.yawar.appointments.application.SlotNotFoundException;
import ec.yawar.appointments.application.port.out.AppointmentRepository.StaleAppointmentVersionException;
import ec.yawar.appointments.domain.AlreadyBookedException;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentNotBookableStateException;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.DonorNotReadyException;
import ec.yawar.appointments.domain.IdempotencyKeyReusedException;
import ec.yawar.appointments.domain.NotEligibleException;
import ec.yawar.appointments.domain.PointClosedException;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.SlotFullException;
import ec.yawar.appointments.domain.SlotId;
import ec.yawar.appointments.domain.SlotInPastException;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/** The status and the stable problem type of every error of the appointments API (ADR-048). */
class ProblemExceptionHandlerAppointmentsTest {

    private static final String TYPE = "https://yawar.ec/problems/";
    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-00000000abcd");

    private final ProblemExceptionHandler handler = new ProblemExceptionHandler();

    private static void assertProblem(ProblemDetail problem, int status, String type) {
        assertThat(problem.getStatus()).isEqualTo(status);
        assertThat(problem.getType().toString()).isEqualTo(TYPE + type);
        assertThat(problem.getTitle()).isNotBlank();
    }

    @Test
    void notFoundsAre404WithTheirOwnTypes() {
        assertProblem(handler.appointmentNotFound(new AppointmentNotFoundException(new AppointmentId(ID))), 404,
                "appointment-not-found");
        assertProblem(handler.slotNotFound(new SlotNotFoundException(new SlotId(ID))), 404, "slot-not-found");
    }

    @Test
    void conflictsAre409() {
        assertProblem(handler.slotFull(new SlotFullException(new SlotId(ID))), 409, "slot-full");
        assertProblem(handler.alreadyBooked(new AlreadyBookedException(new DonorId(ID))), 409, "already-booked");
        assertProblem(handler.notBookableState(
                new AppointmentNotBookableStateException(new AppointmentId(ID), AppointmentStatus.COMPLETED)), 409,
                "appointment-not-bookable-state");
    }

    @Test
    void donorNotReadyIs409WithRetryAfterFive() {
        ResponseEntity<ProblemDetail> response = handler.donorNotReady(new DonorNotReadyException());

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("5");
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("application/problem+json");
        assertProblem(response.getBody(), 409, "donor-not-ready");
    }

    @Test
    void busyIs503WithRetryAfter() {
        ResponseEntity<ProblemDetail> response = handler.busy(new BusyTryAgainException(new RuntimeException("55P03")));

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("1");
        assertProblem(response.getBody(), 503, "busy-try-again");
    }

    @Test
    void notEligibleCarriesTheNextDateWhenThereIsOne() {
        ProblemDetail problem = handler.notEligible(new NotEligibleException(LocalDate.of(2090, 5, 1)));

        assertProblem(problem, 422, "not-eligible");
        assertThat(problem.getProperties()).containsEntry("nextEligibleDate", "2090-05-01");
    }

    @Test
    void notEligibleWithoutADateHasNoDateProperty() {
        ProblemDetail problem = handler.notEligible(new NotEligibleException(null));

        assertProblem(problem, 422, "not-eligible");
        assertThat(problem.getProperties()).isNull();
    }

    @Test
    void unprocessableCasesAre422() {
        assertProblem(handler.slotInPast(new SlotInPastException(new SlotId(ID))), 422, "slot-in-the-past");
        assertProblem(handler.keyReused(new IdempotencyKeyReusedException()), 422, "idempotency-key-reused");
        assertProblem(handler.closed(new PointClosedException(new PointId(ID))), 422, "point-closed");
    }

    @Test
    void aStaleAppointmentIs412() {
        assertProblem(handler.staleAppointment(new StaleAppointmentVersionException(new AppointmentId(ID))), 412,
                "stale-appointment");
    }

    @Test
    void noProblemEchoesAnIdOrADonor() {
        String all = String.join(" ",
                handler.appointmentNotFound(new AppointmentNotFoundException(new AppointmentId(ID))).getDetail(),
                handler.slotNotFound(new SlotNotFoundException(new SlotId(ID))).getDetail(),
                handler.slotFull(new SlotFullException(new SlotId(ID))).getDetail(),
                handler.alreadyBooked(new AlreadyBookedException(new DonorId(ID))).getDetail(),
                handler.slotInPast(new SlotInPastException(new SlotId(ID))).getDetail(),
                handler.closed(new PointClosedException(new PointId(ID))).getDetail());

        assertThat(all).doesNotContain("abcd");
    }
}
