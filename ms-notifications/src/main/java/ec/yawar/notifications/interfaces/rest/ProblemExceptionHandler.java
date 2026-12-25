package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.RefusedException;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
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
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DatabindException;

/**
 * RFC 7807 mapping of the errors of this service. Not a catch-all: anything else stays a 500. The texts are fixed
 * Spanish strings that never echo the request.
 */
@RestControllerAdvice
class ProblemExceptionHandler {

    private static final String TYPE_BASE = "https://yawar.ec/problems/";

    static ErrorResponseException ifMatchRequired() {
        return refusal(problem(HttpStatus.PRECONDITION_REQUIRED, "if-match-required", "Falta If-Match",
                "Envía en If-Match la versión que estás editando."));
    }

    static ErrorResponseException idempotencyKeyRequired() {
        return refusal(problem(HttpStatus.BAD_REQUEST, "idempotency-key-required", "Falta Idempotency-Key",
                "Envía en Idempotency-Key una clave única para esta solicitud."));
    }

    static ErrorResponseException idempotencyKeyInvalid() {
        return refusal(problem(HttpStatus.BAD_REQUEST, "idempotency-key-invalid", "Idempotency-Key no válida",
                "La clave debe tener de 8 a 64 letras, dígitos o los signos . _ : -"));
    }

    static ErrorResponseException invertedDates() {
        ProblemDetail problem = invalidRequest(List.of("from", "to"));
        problem.setDetail("La fecha final no puede ser anterior a la inicial.");
        problem.setProperty("code", "date-range-inverted");
        return refusal(problem);
    }

    @ExceptionHandler(RefusedException.class)
    ResponseEntity<ProblemDetail> refused(RefusedException e) {
        ProblemDetail problem = switch (e.refusal()) {
            case DONOR_NOT_READY -> problem(HttpStatus.CONFLICT, "donor-not-ready", "Tu perfil se está preparando",
                    "Estamos terminando de preparar tu perfil. Intenta de nuevo en unos segundos.");
            case STALE_SETTINGS -> problem(HttpStatus.PRECONDITION_FAILED, "stale-settings",
                    "Tus preferencias cambiaron",
                    "Tus preferencias cambiaron desde que las leíste. Vuelve a cargarlas y repite el cambio.");
            case TELEGRAM_NOT_LINKED -> problem(HttpStatus.CONFLICT, "telegram-not-linked", "Telegram sin vincular",
                    "Vincula primero tu cuenta de Telegram.");
            case TELEGRAM_NOT_AVAILABLE -> problem(HttpStatus.CONFLICT, "telegram-not-available",
                    "Telegram no disponible", "Por ahora solo podemos escribirte por correo.");
            case TELEGRAM_LINK_LIMIT -> problem(HttpStatus.TOO_MANY_REQUESTS, "telegram-link-limit",
                    "Demasiados enlaces",
                    "Pediste demasiados enlaces en la última hora. Espera un momento e inténtalo de nuevo.");
            case NOTIFICATION_NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "notification-not-found",
                    "Mensaje no encontrado", "No encontramos ese mensaje en tu bandeja.");
            case HOSPITAL_SITE_MISSING -> problem(HttpStatus.FORBIDDEN, "hospital-site-missing",
                    "Cuenta sin hospital asignado",
                    "Tu cuenta no tiene un hospital asignado. Pide al administrador que registre tu sede.");
            case HOSPITAL_SITE_INVALID -> problem(HttpStatus.FORBIDDEN, "hospital-site-invalid", "Hospital no válido",
                    "La sede de tu cuenta no tiene un formato válido. Pide al administrador que la corrija.");
            case DONOR_NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "donor-not-found", "Donante no encontrado",
                    "No existe un donante con ese id.");
            case DONOR_NOT_REACHABLE -> problem(HttpStatus.CONFLICT, "donor-not-reachable", "Donante no contactable",
                    "La persona eliminó su cuenta y no conservamos sus datos de contacto.");
            case IDEMPOTENCY_KEY_REUSED -> problem(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reused",
                    "Clave de idempotencia ya usada", "Esa clave ya se usó para una solicitud con otros datos.");
            case UNSUBSCRIBE_LIMIT -> problem(HttpStatus.TOO_MANY_REQUESTS, "unsubscribe-limit",
                    "Demasiados intentos", "Hubo demasiados intentos seguidos. Espera un momento e inténtalo de nuevo.");
        };
        ResponseEntity.BodyBuilder response = ResponseEntity.status(problem.getStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (e.retryAfter() != null) {
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, e.retryAfter().toSeconds())));
        }
        return response.body(problem);
    }

    /** A member of the body that is missing or out of range. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidBody(MethodArgumentNotValidException e) {
        return invalidRequest(e.getFieldErrors().stream().map(FieldError::getField).distinct().sorted().toList());
    }

    /** A body that is not JSON, or a member of another type: the path says which one, never its value. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadableBody(HttpMessageNotReadableException e) {
        List<String> fields = e.getCause() instanceof DatabindException wrong ? wrong.getPath().stream()
                .map(JacksonException.Reference::getPropertyName).filter(Objects::nonNull).limit(1).toList() : List.of();
        return invalidRequest(fields);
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

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ProblemDetail missingParameter(MissingServletRequestParameterException e) {
        return invalidRequest(List.of(e.getParameterName()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail wrongType(MethodArgumentTypeMismatchException e) {
        return invalidRequest(List.of(e.getName()));
    }

    /** Spring's own refusals: an unknown path (404), method (405) or media type (415), with its headers (Allow). */
    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class,
            HttpMediaTypeNotSupportedException.class})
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
            case 415 -> problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported-media-type", "Formato no admitido",
                    "Envía los datos en formato JSON.");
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
