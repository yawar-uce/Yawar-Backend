package ec.yawar.analytics.interfaces.rest;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.model.IdempotencyKeyReusedException;
import ec.yawar.analytics.domain.indicators.InvalidPeriodException;
import java.net.URI;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * The errors of the contract as {@code application/problem+json}: a stable code in {@code type} and fixed Spanish
 * texts. Nothing of the request or of the failure goes back, and no exception is caught that is not listed here.
 */
@RestControllerAdvice
class ProblemExceptionHandler {

    static final String TYPE_BASE = "https://yawar.ec/problems/";

    /** Seconds a client waits before it repeats a request the analytical database could not serve. */
    static final String RETRY_AFTER_SECONDS = "5";
    private static final Logger log = LoggerFactory.getLogger(ProblemExceptionHandler.class);

    @ExceptionHandler(InvalidParameterException.class)
    ProblemDetail invalidParameter(InvalidParameterException e) {
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", e.fields());
        return problem;
    }

    /** The dates can be read, but they do not make a period: the code says which of the two reasons. */
    @ExceptionHandler(InvalidPeriodException.class)
    ProblemDetail invalidPeriod(InvalidPeriodException e) {
        boolean inverted = e.reason() == InvalidPeriodException.Reason.INVERTED;
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "invalid-request", "Datos no válidos", inverted
                ? "La fecha final no puede ser anterior a la inicial." : "El período no puede pasar de 366 días.");
        problem.setProperty("fields", List.of("from", "to"));
        problem.setProperty("code", inverted ? "date-range-inverted" : "date-range-too-long");
        return problem;
    }

    /** A body that is not there or is not JSON. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadableBody(HttpMessageNotReadableException e) {
        return invalidRequest();
    }

    @ExceptionHandler(IdempotencyKeyException.class)
    ProblemDetail idempotencyKey(IdempotencyKeyException e) {
        return e.reason() == IdempotencyKeyException.Reason.REQUIRED
                ? problem(HttpStatus.BAD_REQUEST, "idempotency-key-required", "Falta Idempotency-Key",
                        "Envía en Idempotency-Key una clave única para esta solicitud.")
                : problem(HttpStatus.BAD_REQUEST, "idempotency-key-invalid", "Idempotency-Key no válida",
                        "La clave debe tener de 8 a 64 letras, dígitos o los signos . _ : -");
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail idempotencyKeyReused(IdempotencyKeyReusedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reused", "Clave de idempotencia ya usada",
                "Esa clave ya se usó para una solicitud con otros datos.");
    }

    @ExceptionHandler(TrainingRunNotFoundException.class)
    ProblemDetail trainingRunNotFound(TrainingRunNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "training-run-not-found", "Entrenamiento no encontrado",
                "No encontramos ese entrenamiento.");
    }

    /** ClickHouse does not answer: the client is told when to come back, never a figure in its place. */
    @ExceptionHandler(AnalyticsUnavailableException.class)
    ResponseEntity<ProblemDetail> unavailable(AnalyticsUnavailableException e) {
        log.error("The analytical database does not answer ({})", e.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem(HttpStatus.SERVICE_UNAVAILABLE, "analytics-unavailable", "Indicadores no disponibles",
                        "No pudimos consultar los indicadores. Intenta de nuevo en unos segundos."));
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
