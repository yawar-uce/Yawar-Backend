package ec.yawar.traceability.interfaces.rest;

import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * RFC 7807 mapping of the errors of this service. Not a catch-all: anything else stays a 500. The texts are fixed
 * Spanish strings that never echo the request.
 */
@RestControllerAdvice
class ProblemExceptionHandler {

    private static final String TYPE_BASE = "https://yawar.ec/problems/";

    static ErrorResponseException unitNotFound() {
        return refusal(problem(HttpStatus.NOT_FOUND, "unit-not-found", "Unidad no encontrada",
                "No hay ningún registro de esa unidad."));
    }

    static ErrorResponseException donorFilterNotAllowed() {
        return refusal(problem(HttpStatus.FORBIDDEN, "donor-filter-not-allowed", "Búsqueda no permitida",
                "Solo auditoría y administración pueden buscar por donante."));
    }

    /** @param code one of {@code date-range-required}, {@code -inverted} and {@code -too-long} */
    static ErrorResponseException invalidDates(String code, String detail) {
        ProblemDetail problem = invalidRequest(List.of("from", "to"));
        problem.setDetail(detail);
        problem.setProperty("code", code);
        return refusal(problem);
    }

    /** The controller built the problem; this renders it. */
    @ExceptionHandler(ErrorResponseException.class)
    ProblemDetail refused(ErrorResponseException e) {
        return e.getBody();
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail invalidParameter(HandlerMethodValidationException e) {
        return invalidRequest(e.getParameterValidationResults().stream()
                .map(r -> r.getMethodParameter().getParameterName()).distinct().sorted().toList());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail wrongType(MethodArgumentTypeMismatchException e) {
        return invalidRequest(List.of(e.getName()));
    }

    /** Spring's own refusals: an unknown path (404) or method (405), with its headers (Allow). */
    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    ResponseEntity<ProblemDetail> notServed(Exception e) {
        ErrorResponse refusal = (ErrorResponse) e;
        return ResponseEntity.status(refusal.getStatusCode()).headers(refusal.getHeaders())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(generic(refusal.getStatusCode()));
    }

    /** The problem of a status that no rule of this service explains. */
    static ProblemDetail generic(HttpStatusCode status) {
        return switch (status.value()) {
            case 404 -> problem(HttpStatus.NOT_FOUND, "not-found", "No encontrado",
                    "La dirección solicitada no existe.");
            case 405 -> problem(HttpStatus.METHOD_NOT_ALLOWED, "method-not-allowed", "Método no permitido",
                    "Esa operación no existe para esta dirección.");
            case 500 -> problem(HttpStatus.INTERNAL_SERVER_ERROR, "internal-error", "Error interno",
                    "Ocurrió un error inesperado. Inténtalo de nuevo más tarde.");
            default -> ProblemDetail.forStatus(status);
        };
    }

    static ProblemDetail invalidRequest(List<String> fields) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "invalid-request", "Datos no válidos",
                "Revisa los datos enviados.");
        problem.setProperty("fields", fields);
        return problem;
    }

    static ErrorResponseException refusal(ProblemDetail problem) {
        return new ErrorResponseException(HttpStatusCode.valueOf(problem.getStatus()), problem, null);
    }

    private static ProblemDetail problem(HttpStatus status, String code, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create(TYPE_BASE + code));
        problem.setTitle(title);
        return problem;
    }
}
