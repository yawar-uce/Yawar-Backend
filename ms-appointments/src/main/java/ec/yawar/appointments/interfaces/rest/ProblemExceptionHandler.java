package ec.yawar.appointments.interfaces.rest;

import ec.yawar.appointments.application.InvalidPointException;
import ec.yawar.appointments.application.PointNotFoundException;
import ec.yawar.appointments.application.port.out.StalePointVersionException;
import ec.yawar.appointments.domain.PointClosedException;
import java.net.URI;
import java.util.List;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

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

    /** A lock wait that timed out or a deadlock: the transaction was rolled back, so repeating is safe. */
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
