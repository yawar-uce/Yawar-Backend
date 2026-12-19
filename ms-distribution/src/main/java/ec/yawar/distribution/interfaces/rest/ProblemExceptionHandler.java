package ec.yawar.distribution.interfaces.rest;

import ec.yawar.distribution.application.HospitalCodeRequiredException;
import ec.yawar.distribution.application.HospitalSiteException;
import ec.yawar.distribution.application.RequestNotFoundException;
import ec.yawar.distribution.application.StaleRequestVersionException;
import ec.yawar.distribution.application.UnknownHospitalException;
import ec.yawar.distribution.domain.IdempotencyKeyReusedException;
import ec.yawar.distribution.domain.InvalidRequestTransitionException;
import ec.yawar.distribution.domain.StepInProgressException;
import java.net.URI;
import java.util.List;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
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

/**
 * RFC 7807 mapping of the errors of this service. Deliberately not a catch-all: anything else stays a 500. The code of
 * each problem is the {@code ERROR_CODE} of its exception; texts are fixed Spanish strings that never echo the request.
 */
@RestControllerAdvice
class ProblemExceptionHandler {

    static final String TYPE_BASE = "https://yawar.ec/problems/";

    @ExceptionHandler(RequestNotFoundException.class)
    ProblemDetail requestNotFound(RequestNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, RequestNotFoundException.ERROR_CODE, "Solicitud no encontrada",
                "No existe una solicitud con ese id.");
    }

    @ExceptionHandler(HospitalSiteException.class)
    ProblemDetail hospitalSite(HospitalSiteException e) {
        return switch (e.reason()) {
            case MISSING -> problem(HttpStatus.FORBIDDEN, e.code(), "Cuenta sin hospital asignado",
                    "Tu cuenta no tiene un hospital asignado. Pide al administrador que registre tu sede.");
            case INVALID -> problem(HttpStatus.FORBIDDEN, e.code(), "Hospital no válido",
                    "La sede de tu cuenta no tiene un formato válido. Pide al administrador que la corrija.");
            case NOT_ALLOWED -> problem(HttpStatus.FORBIDDEN, e.code(), "Hospital no permitido",
                    "Solo puedes registrar solicitudes de tu propio hospital.");
        };
    }

    @ExceptionHandler(HospitalCodeRequiredException.class)
    ProblemDetail hospitalCodeRequired(HospitalCodeRequiredException e) {
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", List.of("hospitalCode"));
        return problem;
    }

    /** An {@code invalid-request} like the others, with the precise reason in {@code code}. */
    @ExceptionHandler(UnknownHospitalException.class)
    ProblemDetail unknownHospital(UnknownHospitalException e) {
        ProblemDetail problem = invalidRequest();
        problem.setDetail("Ese hospital no está registrado. Revisa el código.");
        problem.setProperty("fields", List.of("hospitalCode"));
        problem.setProperty("code", UnknownHospitalException.ERROR_CODE);
        return problem;
    }

    @ExceptionHandler(StaleRequestVersionException.class)
    ProblemDetail staleRequest(StaleRequestVersionException e) {
        return problem(HttpStatus.PRECONDITION_FAILED, StaleRequestVersionException.ERROR_CODE,
                "La solicitud cambió",
                "La solicitud cambió desde que la leíste. Vuelve a cargarla y repite la operación.");
    }

    /** {@code from} and {@code to} are states of the request (enum names), not request data. */
    @ExceptionHandler(InvalidRequestTransitionException.class)
    ProblemDetail invalidTransition(InvalidRequestTransitionException e) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, InvalidRequestTransitionException.ERROR_CODE,
                "Cambio de estado no permitido", "La solicitud no puede pasar a ese estado desde su estado actual.");
        problem.setProperty("from", e.from().name());
        problem.setProperty("to", e.to().name());
        return problem;
    }

    @ExceptionHandler(StepInProgressException.class)
    ProblemDetail stepInProgress(StepInProgressException e) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, StepInProgressException.ERROR_CODE,
                "Operación en curso", "La solicitud espera la respuesta del inventario. Inténtalo en unos segundos.");
        problem.setProperty("pendingStep", e.step().name());
        return problem;
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail keyReused(IdempotencyKeyReusedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, IdempotencyKeyReusedException.ERROR_CODE,
                "Clave de idempotencia ya usada", "Esa clave ya se usó para una solicitud con otros datos.");
    }

    /**
     * An optimistic-lock failure at flush, a deadlock or a lock wait that timed out: the transaction was rolled back,
     * so repeating is safe.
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

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail wrongType(MethodArgumentTypeMismatchException e) {
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", List.of(e.getName()));
        return problem;
    }

    /** A missing If-Match (428) or a bad Idempotency-Key (400): the controller built the problem, this renders it. */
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

    /** The 428 of a write without {@code If-Match}. */
    static ErrorResponseException ifMatchRequired() {
        ProblemDetail problem = problem(HttpStatus.PRECONDITION_REQUIRED, "if-match-required", "Falta If-Match",
                "Envía en If-Match la versión que estás editando.");
        return new ErrorResponseException(HttpStatus.PRECONDITION_REQUIRED, problem, null);
    }

    static ErrorResponseException idempotencyKeyRequired() {
        return new ErrorResponseException(HttpStatus.BAD_REQUEST, problem(HttpStatus.BAD_REQUEST,
                "idempotency-key-required", "Falta Idempotency-Key",
                "Envía en Idempotency-Key una clave única para esta solicitud."), null);
    }

    static ErrorResponseException idempotencyKeyInvalid() {
        return new ErrorResponseException(HttpStatus.BAD_REQUEST, problem(HttpStatus.BAD_REQUEST,
                "idempotency-key-invalid", "Idempotency-Key no válida",
                "La clave debe tener de 8 a 64 letras, dígitos o los signos . _ : -"), null);
    }

    static ProblemDetail problem(HttpStatus status, String type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create(TYPE_BASE + type));
        problem.setTitle(title);
        return problem;
    }
}
