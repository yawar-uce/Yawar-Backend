package ec.yawar.appointments.interfaces.rest;

import ec.yawar.appointments.application.AppointmentNotFoundException;
import ec.yawar.appointments.application.BusyTryAgainException;
import ec.yawar.appointments.application.IntakeDateOutOfRangeException;
import ec.yawar.appointments.application.InvalidPointException;
import ec.yawar.appointments.application.PointNotFoundException;
import ec.yawar.appointments.application.SlotNotFoundException;
import ec.yawar.appointments.application.port.out.AppointmentRepository.StaleAppointmentVersionException;
import ec.yawar.appointments.application.port.out.StalePointVersionException;
import ec.yawar.appointments.domain.AlreadyBookedException;
import ec.yawar.appointments.domain.AppointmentNotBookableStateException;
import ec.yawar.appointments.domain.Donation;
import ec.yawar.appointments.domain.DonorNotReadyException;
import ec.yawar.appointments.domain.IdempotencyKeyReusedException;
import ec.yawar.appointments.domain.NotEligibleException;
import ec.yawar.appointments.domain.PointClosedException;
import ec.yawar.appointments.domain.SlotFullException;
import ec.yawar.appointments.domain.SlotInPastException;
import java.net.URI;
import java.util.List;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** RFC 7807 mapping of the errors of this service. Deliberately not a catch-all: anything else stays a 500. */
@RestControllerAdvice
class ProblemExceptionHandler {

    static final String TYPE_BASE = "https://yawar.ec/problems/";

    @ExceptionHandler(PointNotFoundException.class)
    ProblemDetail notFound(PointNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "point-not-found", "Punto no encontrado",
                "No existe un punto de donación con ese id.");
    }

    @ExceptionHandler(StalePointVersionException.class)
    ProblemDetail stale(StalePointVersionException e) {
        return problem(HttpStatus.PRECONDITION_FAILED, "stale-point", "El punto cambió",
                "El punto cambió mientras lo editabas. Vuelve a cargarlo y repite el cambio.");
    }

    @ExceptionHandler(PointClosedException.class)
    ProblemDetail closed(PointClosedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "point-closed", "Punto cerrado",
                "El punto está cerrado: no se puede modificar ni ofrecer para citas.");
    }

    /** The reason is the text of the domain rule that failed (fixed strings, no user input). */
    @ExceptionHandler(InvalidPointException.class)
    ProblemDetail invalidPoint(InvalidPointException e) {
        ProblemDetail problem = problem(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-point", "Datos del punto no válidos",
                "Los datos del punto no cumplen las reglas de negocio.");
        problem.setProperty("reason", e.getMessage());
        return problem;
    }

    // --- appointments (ADR-048). Fixed texts only: no id, slot, donor or date of the request is echoed. ---

    @ExceptionHandler(AppointmentNotFoundException.class)
    ProblemDetail appointmentNotFound(AppointmentNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, AppointmentNotFoundException.ERROR_CODE, "Cita no encontrada",
                "No existe una cita con ese id.");
    }

    @ExceptionHandler(SlotNotFoundException.class)
    ProblemDetail slotNotFound(SlotNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, SlotNotFoundException.ERROR_CODE, "Horario no encontrado",
                "No existe un horario con ese id.");
    }

    @ExceptionHandler(SlotFullException.class)
    ProblemDetail slotFull(SlotFullException e) {
        return problem(HttpStatus.CONFLICT, "slot-full", "Horario completo", "Ya no quedan lugares en ese horario.");
    }

    @ExceptionHandler(AlreadyBookedException.class)
    ProblemDetail alreadyBooked(AlreadyBookedException e) {
        return problem(HttpStatus.CONFLICT, AlreadyBookedException.ERROR_CODE, "Ya tienes una cita",
                "Ya tienes una cita activa o una cita ese día.");
    }

    @ExceptionHandler(AppointmentNotBookableStateException.class)
    ProblemDetail notBookableState(AppointmentNotBookableStateException e) {
        return problem(HttpStatus.CONFLICT, AppointmentNotBookableStateException.ERROR_CODE, "La cita ya no se puede cambiar",
                "Solo una cita reservada se puede cancelar, mover o completar con una donación.");
    }

    /** Intake refused for a reason of the appointment or the donor profile; nothing was written (YAW-240). */
    @ExceptionHandler(Donation.IntakeRefusedException.class)
    ProblemDetail intakeRefused(Donation.IntakeRefusedException e) {
        return switch (e.refusal()) {
            case ALREADY_RECORDED -> problem(HttpStatus.CONFLICT, e.code(), "Donación ya registrada",
                    "La donación de esta cita ya fue registrada.");
            case NOT_TODAY -> problem(HttpStatus.UNPROCESSABLE_CONTENT, e.code(), "La cita no es de hoy",
                    "Solo se puede registrar la donación de una cita del día de hoy.");
            case PROFILE_INCOMPLETE -> problem(HttpStatus.UNPROCESSABLE_CONTENT, e.code(), "Perfil incompleto",
                    "Faltan datos obligatorios del donante. Complétalos antes de registrar la donación.");
        };
    }

    /** The profile of the caller has not reached this service yet; it normally does within seconds. */
    @ExceptionHandler(DonorNotReadyException.class)
    ResponseEntity<ProblemDetail> donorNotReady(DonorNotReadyException e) {
        return withRetryAfter(HttpStatus.CONFLICT, 5, problem(HttpStatus.CONFLICT, DonorNotReadyException.ERROR_CODE,
                "Perfil aún no disponible", "El perfil todavía no está listo para esta operación. Intenta de nuevo en unos segundos."));
    }

    /** {@code nextEligibleDate} (ISO local date) is the first day the donor can book for; absent when unknown. */
    @ExceptionHandler(NotEligibleException.class)
    ProblemDetail notEligible(NotEligibleException e) {
        ProblemDetail problem = problem(HttpStatus.UNPROCESSABLE_CONTENT, NotEligibleException.ERROR_CODE, "No puedes donar aún",
                e.nextEligibleDate() == null ? "No cumples los requisitos para donar en esa fecha."
                        : "Podrá donar o reservar a partir de la fecha indicada en nextEligibleDate.");
        if (e.nextEligibleDate() != null) {
            problem.setProperty("nextEligibleDate", e.nextEligibleDate().toString());
        }
        return problem;
    }

    @ExceptionHandler(SlotInPastException.class)
    ProblemDetail slotInPast(SlotInPastException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, SlotInPastException.ERROR_CODE, "Horario ya iniciado",
                "Ese horario ya comenzó.");
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail keyReused(IdempotencyKeyReusedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, IdempotencyKeyReusedException.ERROR_CODE, "Idempotency-Key ya usado",
                "Esa Idempotency-Key ya se usó para otra operación. Usa una nueva clave.");
    }

    @ExceptionHandler(StaleAppointmentVersionException.class)
    ProblemDetail staleAppointment(StaleAppointmentVersionException e) {
        return problem(HttpStatus.PRECONDITION_FAILED, "stale-appointment", "La cita cambió",
                "La cita cambió desde que la leíste. Vuelve a cargarla y repite el cambio.");
    }

    /**
     * A lock was not available in time, or the bounded deadlock/serialization retries ran out; nothing changed, so
     * the same request may be repeated.
     */
    @ExceptionHandler(BusyTryAgainException.class)
    ResponseEntity<ProblemDetail> busy(BusyTryAgainException e) {
        return withRetryAfter(HttpStatus.SERVICE_UNAVAILABLE, 1, problem(HttpStatus.SERVICE_UNAVAILABLE,
                BusyTryAgainException.ERROR_CODE, "Servicio ocupado", "El recurso está ocupado. Repite la solicitud en un momento."));
    }

    private static ResponseEntity<ProblemDetail> withRetryAfter(HttpStatus status, int seconds, ProblemDetail problem) {
        return ResponseEntity.status(status).header(HttpHeaders.RETRY_AFTER, String.valueOf(seconds))
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
    }

    /**
     * A lock wait that timed out or a deadlock outside the booking service (the point edit): the transaction was
     * rolled back, so repeating is safe. The appointments operations never end here: they answer 503 busy-try-again.
     */
    @ExceptionHandler({ConcurrencyFailureException.class, UncategorizedSQLException.class})
    ProblemDetail concurrentChange(DataAccessException e) {
        // Spring leaves PostgreSQL lock timeout (55P03) uncategorized; any other such error stays a 500.
        if (e instanceof UncategorizedSQLException sql && !"55P03".equals(sql.getSQLException().getSQLState())) {
            throw sql;
        }
        return problem(HttpStatus.CONFLICT, "concurrent-change", "Cambio simultáneo",
                "Los datos cambiaban al mismo tiempo y no se guardó nada. Repite la operación.");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalid(MethodArgumentNotValidException e) {
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getField).distinct().sorted().toList());
        return problem;
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail invalidParameter(HandlerMethodValidationException e) {
        List<String> parameters = e.getParameterValidationResults().stream()
                .map(r -> r.getMethodParameter().getParameterName()).distinct().sorted().toList();
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", parameters);
        return problem;
    }

    /** The date of the intake list is out of its range: a parameter problem like a malformed date, so 400. */
    @ExceptionHandler(IntakeDateOutOfRangeException.class)
    ProblemDetail intakeDateOutOfRange(IntakeDateOutOfRangeException e) {
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", List.of("date"));
        return problem;
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail wrongType(MethodArgumentTypeMismatchException e) {
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", List.of(e.getName()));
        return problem;
    }

    /** The 428 of a missing If-Match: the controller already built its problem, this only renders it. */
    @ExceptionHandler(ErrorResponseException.class)
    ResponseEntity<ProblemDetail> errorResponse(ErrorResponseException e) {
        return ResponseEntity.status(e.getStatusCode()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(e.getBody());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadable(HttpMessageNotReadableException e) {
        return invalidRequest();
    }

    /**
     * Spring's own refusals of a request no controller method takes: an unknown path (404), method (405) or body
     * type (415). Same status and headers (Allow, Accept) as Spring gives them, with a code instead of no body.
     */
    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class,
            HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ProblemDetail> notServed(Exception e) {
        ErrorResponse refusal = (ErrorResponse) e;
        return ResponseEntity.status(refusal.getStatusCode()).headers(refusal.getHeaders())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(generic(refusal.getStatusCode()));
    }

    /**
     * The problem of a status that no rule of this service explains. Fixed texts: nothing of the request or of the
     * failure goes back. A status without a code of its own gets no type ({@code about:blank}).
     */
    static ProblemDetail generic(HttpStatusCode status) {
        return switch (status.value()) {
            case 404 -> problem(HttpStatus.NOT_FOUND, "not-found", "No encontrado",
                    "La dirección solicitada no existe.");
            case 405 -> problem(HttpStatus.METHOD_NOT_ALLOWED, "method-not-allowed", "Método no permitido",
                    "Esa operación no existe para esta dirección.");
            case 415 -> problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported-media-type", "Formato no admitido",
                    "Envía el cuerpo de la solicitud como application/json.");
            case 500 -> problem(HttpStatus.INTERNAL_SERVER_ERROR, "internal-error", "Error interno",
                    "Ocurrió un error inesperado. Inténtalo de nuevo más tarde.");
            default -> ProblemDetail.forStatus(status);
        };
    }

    static ProblemDetail invalidRequest() {
        return problem(HttpStatus.BAD_REQUEST, "invalid-request", "Datos no válidos", "Revisa los datos enviados.");
    }

    static ProblemDetail problem(HttpStatus status, String type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create(TYPE_BASE + type));
        problem.setTitle(title);
        return problem;
    }
}
