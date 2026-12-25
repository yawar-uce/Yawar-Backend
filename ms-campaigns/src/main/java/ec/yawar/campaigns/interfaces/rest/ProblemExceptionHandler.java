package ec.yawar.campaigns.interfaces.rest;

import ec.yawar.campaigns.application.CampaignAlreadyOpenException;
import ec.yawar.campaigns.application.CampaignNotFoundException;
import ec.yawar.campaigns.application.CampaignService;
import ec.yawar.campaigns.application.ConcurrentChangeException;
import ec.yawar.campaigns.application.IdempotencyKeyReusedException;
import ec.yawar.campaigns.application.StaleCampaignException;
import ec.yawar.campaigns.application.UnknownTemplateException;
import ec.yawar.campaigns.domain.CampaignWithoutRecipientsException;
import ec.yawar.campaigns.domain.InvalidCampaignTransitionException;
import java.net.URI;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.transaction.CannotCreateTransactionException;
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
 * RFC 7807 mapping of the errors of this service. Deliberately not a catch-all: anything else stays a 500. The texts
 * are fixed Spanish strings that never echo the request.
 */
@RestControllerAdvice
class ProblemExceptionHandler {

    static final String TYPE_BASE = "https://yawar.ec/problems/";

    /** Seconds a client waits before it repeats a request the database could not serve. */
    private static final String RETRY_AFTER_SECONDS = "5";
    private static final Logger log = LoggerFactory.getLogger(ProblemExceptionHandler.class);

    private final CampaignService campaigns;

    ProblemExceptionHandler(CampaignService campaigns) {
        this.campaigns = campaigns;
    }

    @ExceptionHandler(CampaignNotFoundException.class)
    ProblemDetail campaignNotFound(CampaignNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "campaign-not-found", "Campaña no encontrada",
                "No encontramos esa campaña.");
    }

    /** {@code campaignId} is the open one, read now: it is what the user is taken to. */
    @ExceptionHandler(CampaignAlreadyOpenException.class)
    ProblemDetail alreadyOpen(CampaignAlreadyOpenException e) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, "campaign-already-open", "Ya hay una campaña abierta",
                "Ya existe una campaña abierta para ese tipo de sangre y ese punto.");
        campaigns.openCampaign(e.bloodType(), e.pointId())
                .ifPresent(open -> problem.setProperty("campaignId", open.toString()));
        return problem;
    }

    @ExceptionHandler(StaleCampaignException.class)
    ProblemDetail stale(StaleCampaignException e) {
        return problem(HttpStatus.PRECONDITION_FAILED, "stale-campaign", "La campaña cambió",
                "La campaña cambió mientras la veías. Vuelve a cargarla e intenta de nuevo.");
    }

    /** {@code from} and {@code to} are states of the campaign (enum names), not request data. */
    @ExceptionHandler(InvalidCampaignTransitionException.class)
    ProblemDetail invalidTransition(InvalidCampaignTransitionException e) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, "invalid-campaign-transition",
                "Cambio de estado no permitido",
                "La campaña no puede pasar de " + e.from().name() + " a " + e.to().name() + ".");
        problem.setProperty("from", e.from().name());
        problem.setProperty("to", e.to().name());
        return problem;
    }

    @ExceptionHandler(CampaignWithoutRecipientsException.class)
    ProblemDetail withoutRecipients(CampaignWithoutRecipientsException e) {
        return problem(HttpStatus.CONFLICT, "campaign-without-recipients", "Campaña sin destinatarios",
                "Por ahora no hay donantes a quienes invitar con esta campaña.");
    }

    @ExceptionHandler(UnknownTemplateException.class)
    ProblemDetail unknownTemplate(UnknownTemplateException e) {
        ProblemDetail problem = invalidRequest();
        problem.setProperty("fields", List.of("templateId"));
        return problem;
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail keyReused(IdempotencyKeyReusedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reused", "Clave de idempotencia ya usada",
                "Esa clave ya se usó para una solicitud con otros datos.");
    }

    /** The transaction was rolled back, so repeating is safe. */
    @ExceptionHandler(ConcurrentChangeException.class)
    ProblemDetail concurrentChange(ConcurrentChangeException e) {
        return problem(HttpStatus.CONFLICT, "concurrent-change", "Cambio simultáneo",
                "Los datos cambiaban al mismo tiempo y no se guardó nada. Repite la operación.");
    }

    /**
     * MongoDB does not answer (no server in time, a broken connection, a transaction that cannot start): the client
     * is told when to come back, and nothing of the failure.
     */
    @ExceptionHandler({DataAccessResourceFailureException.class, CannotCreateTransactionException.class})
    ResponseEntity<ProblemDetail> databaseDown(Exception e) {
        log.error("The database does not answer ({})", e.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem(HttpStatus.SERVICE_UNAVAILABLE, "campaigns-unavailable", "Servicio no disponible",
                        "No pudimos consultar las campañas. Intenta de nuevo en unos segundos."));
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
                .map(result -> result.getMethodParameter().getParameterName()).distinct().sorted().toList());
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
