package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.application.UnitLifecycleService.UnitNotFoundException;
import ec.yawar.inventory.application.port.out.BloodUnitRepository.StaleUnitVersionException;
import ec.yawar.inventory.application.port.out.StockRepository.StaleThresholdsVersionException;
import ec.yawar.inventory.domain.InvalidUnitTransitionException;
import ec.yawar.inventory.domain.StockThresholds.InvalidThresholdsException;
import ec.yawar.inventory.domain.UnitRuleException;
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

    @ExceptionHandler(UnitNotFoundException.class)
    ProblemDetail unitNotFound(UnitNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, UnitNotFoundException.ERROR_CODE, "Unidad no encontrada",
                "No existe una unidad de sangre con ese id.");
    }

    @ExceptionHandler(StaleUnitVersionException.class)
    ProblemDetail staleUnit(StaleUnitVersionException e) {
        return problem(HttpStatus.PRECONDITION_FAILED, StaleUnitVersionException.ERROR_CODE, "La unidad cambió",
                "La unidad cambió desde que la leíste. Vuelve a cargarla y repite el cambio.");
    }

    /** {@code from} and {@code to} are states of the unit (enum names), not request data. */
    @ExceptionHandler(InvalidUnitTransitionException.class)
    ProblemDetail invalidTransition(InvalidUnitTransitionException e) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, InvalidUnitTransitionException.ERROR_CODE,
                "Cambio de estado no permitido", "La unidad no puede pasar a ese estado desde su estado actual.");
        problem.setProperty("from", e.from().name());
        problem.setProperty("to", e.to().name());
        return problem;
    }

    @ExceptionHandler(UnitRuleException.class)
    ProblemDetail unitRule(UnitRuleException e) {
        return switch (e.rule()) {
            case BLOOD_TYPE_REQUIRED -> problem(HttpStatus.UNPROCESSABLE_CONTENT, e.code(), "Falta el grupo sanguíneo",
                    "Confirma el grupo sanguíneo de la unidad para liberarla.");
            case UNIT_EXPIRED -> problem(HttpStatus.UNPROCESSABLE_CONTENT, e.code(), "Unidad caducada",
                    "La unidad ya caducó y no se puede liberar ni entregar.");
            case DISCARD_REASON_REQUIRED -> problem(HttpStatus.UNPROCESSABLE_CONTENT, e.code(),
                    "Falta el motivo del descarte", "Indica un motivo válido para descartar la unidad.");
            case STATE_NOT_SETTABLE -> problem(HttpStatus.UNPROCESSABLE_CONTENT, e.code(), "Estado no permitido",
                    "Solo se puede poner una unidad en cuarentena o descartarla.");
        };
    }

    @ExceptionHandler(StaleThresholdsVersionException.class)
    ProblemDetail staleThresholds(StaleThresholdsVersionException e) {
        return problem(HttpStatus.PRECONDITION_FAILED, StaleThresholdsVersionException.ERROR_CODE,
                "Los umbrales cambiaron",
                "Los umbrales cambiaron desde que los leíste. Vuelve a cargarlos y repite el cambio.");
    }

    /** The reason is the text of the domain rule that failed (fixed strings, no user input). */
    @ExceptionHandler(InvalidThresholdsException.class)
    ProblemDetail invalidThresholds(InvalidThresholdsException e) {
        ProblemDetail problem = problem(HttpStatus.UNPROCESSABLE_CONTENT, InvalidThresholdsException.ERROR_CODE,
                "Umbrales no válidos", "Los umbrales no cumplen las reglas de negocio.");
        problem.setProperty("reason", e.getMessage());
        return problem;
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

    /** The 428 of a write without {@code If-Match}. */
    static ErrorResponseException ifMatchRequired() {
        ProblemDetail problem = problem(HttpStatus.PRECONDITION_REQUIRED, "if-match-required", "Falta If-Match",
                "Envía en If-Match la versión que estás editando.");
        return new ErrorResponseException(HttpStatus.PRECONDITION_REQUIRED, problem, null);
    }

    static ProblemDetail problem(HttpStatus status, String type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create(TYPE_BASE + type));
        problem.setTitle(title);
        return problem;
    }
}
