package ec.yawar.coldchain.interfaces.rest;

import ec.yawar.coldchain.application.FridgeErrors.DuplicateFridgeException;
import ec.yawar.coldchain.application.FridgeErrors.FridgeNotFoundException;
import ec.yawar.coldchain.application.FridgeErrors.IdempotencyKeyReusedException;
import ec.yawar.coldchain.application.FridgeErrors.InvalidExcursionsQueryException;
import ec.yawar.coldchain.application.FridgeReadingsUseCase.InvalidReadingsQueryException;
import ec.yawar.coldchain.domain.InvalidFridgeException;
import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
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

    @ExceptionHandler(FridgeNotFoundException.class)
    ProblemDetail notFound(FridgeNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "fridge-not-found", "Refrigerador no encontrado",
                "No existe un refrigerador con ese id.");
    }

    @ExceptionHandler(DuplicateFridgeException.class)
    ProblemDetail duplicate(DuplicateFridgeException e) {
        return problem(HttpStatus.CONFLICT, "duplicate-fridge", "Refrigerador repetido",
                "Ya hay un refrigerador con esa etiqueta en esa ubicación.");
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail keyReused(IdempotencyKeyReusedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reused", "Idempotency-Key ya usado",
                "Esa Idempotency-Key ya se usó para otro refrigerador. Usa una nueva clave.");
    }

    /** The reason is the text of the domain rule that failed (fixed strings, no user input). */
    @ExceptionHandler(InvalidFridgeException.class)
    ProblemDetail invalidFridge(InvalidFridgeException e) {
        ProblemDetail problem = problem(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-fridge",
                "Datos del refrigerador no válidos", "Los datos del refrigerador no cumplen las reglas de negocio.");
        problem.setProperty("reason", e.getMessage());
        return problem;
    }

    /** The period or the resolution asked for is not allowed: a problem of the request parameters. */
    @ExceptionHandler(InvalidReadingsQueryException.class)
    ProblemDetail invalidQuery(InvalidReadingsQueryException e) {
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", List.of(e.field()));
        return problem;
    }

    /** The period of the excursion history is not allowed: a problem of the request parameters. */
    @ExceptionHandler(InvalidExcursionsQueryException.class)
    ProblemDetail invalidExcursionsQuery(InvalidExcursionsQueryException e) {
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", List.of(e.field()));
        return problem;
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
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", e.getParameterValidationResults().stream()
                .map(r -> r.getMethodParameter().getParameterName()).distinct().sorted().toList());
        return problem;
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail wrongType(MethodArgumentTypeMismatchException e) {
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", List.of(e.getName()));
        return problem;
    }

    /** A problem the controller already built (a bad Idempotency-Key header): this only renders it. */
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
