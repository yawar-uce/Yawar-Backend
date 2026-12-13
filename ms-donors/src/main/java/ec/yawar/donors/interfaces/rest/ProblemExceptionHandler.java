package ec.yawar.donors.interfaces.rest;

import ec.yawar.donors.application.BloodTypeCorrectionUseCase;
import ec.yawar.donors.application.ConfirmBloodTypeUseCase;
import ec.yawar.donors.application.ConsentRequiredException;
import ec.yawar.donors.application.DeleteMyAccountUseCase;
import ec.yawar.donors.application.DonorNotFoundException;
import ec.yawar.donors.application.GetOrCreateDonorUseCase;
import ec.yawar.donors.application.StaleProfileException;
import ec.yawar.donors.application.port.IdentityAccounts;
import ec.yawar.donors.domain.BloodTypeConfirmedException;
import ec.yawar.donors.domain.ConsentNotRevocableException;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** RFC 7807 mapping of the domain errors of this service. Deliberately not a catch-all. */
@RestControllerAdvice
class ProblemExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ProblemExceptionHandler.class);

    @ExceptionHandler(ConsentRequiredException.class)
    ProblemDetail consentRequired(ConsentRequiredException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                "Necesitamos tu consentimiento para tratar tus datos (LOPDP) y crear tu perfil de donante.");
        problem.setType(URI.create("https://yawar.ec/problems/consent-required"));
        problem.setTitle("Consentimiento requerido");
        return problem;
    }

    @ExceptionHandler(DonorNotFoundException.class)
    ProblemDetail notFound(DonorNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "profile-not-found", "Perfil no encontrado",
                "Aún no tienes un perfil de donante: vuelve a iniciar sesión.");
    }

    /** Without a handler Spring answers the bare status through /error, which is not a problem document. */
    @ExceptionHandler(IfMatchRequiredException.class)
    ProblemDetail ifMatchRequired(IfMatchRequiredException e) {
        return problem(HttpStatus.PRECONDITION_REQUIRED, "if-match-required", "Falta If-Match",
                "Envía en If-Match la versión que estás editando.");
    }

    @ExceptionHandler(StaleProfileException.class)
    ProblemDetail stale(StaleProfileException e) {
        return problem(HttpStatus.PRECONDITION_FAILED, "stale-profile", "El perfil cambió",
                "Tu perfil cambió mientras lo editabas. Vuelve a cargarlo y repite el cambio.");
    }

    @ExceptionHandler(BloodTypeConfirmedException.class)
    ProblemDetail confirmed(BloodTypeConfirmedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "blood-type-confirmed", "Tipo de sangre confirmado",
                "Tu tipo de sangre ya está confirmado y no se puede editar. Pide una corrección al personal.");
    }

    @ExceptionHandler(ConsentNotRevocableException.class)
    ProblemDetail notRevocable(ConsentNotRevocableException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "consent-not-revocable", "Consentimiento necesario",
                "Tu perfil necesita el tratamiento de datos: retirarlo implica eliminar tu cuenta.");
    }

    @ExceptionHandler(ConfirmBloodTypeUseCase.UnknownDonorException.class)
    ProblemDetail unknownDonor(ConfirmBloodTypeUseCase.UnknownDonorException e) {
        return problem(HttpStatus.NOT_FOUND, "profile-not-found", "Perfil no encontrado",
                "No existe un donante con ese id.");
    }

    @ExceptionHandler(ConfirmBloodTypeUseCase.ConcurrentChangeException.class)
    ProblemDetail concurrentConfirmation(ConfirmBloodTypeUseCase.ConcurrentChangeException e) {
        return problem(HttpStatus.CONFLICT, "blood-type-conflict", "Cambio simultáneo",
                "El perfil del donante cambió al mismo tiempo. Repite la confirmación.");
    }

    @ExceptionHandler(BloodTypeCorrectionUseCase.NotConfirmedException.class)
    ProblemDetail notConfirmed(BloodTypeCorrectionUseCase.NotConfirmedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "blood-type-not-confirmed", "Tipo de sangre sin confirmar",
                "Tu tipo de sangre aún no está confirmado: puedes editarlo en tu perfil.");
    }

    /** The detail is fixed: neither the email of the account nor the one typed goes back. */
    @ExceptionHandler(DeleteMyAccountUseCase.EmailNotConfirmedException.class)
    ProblemDetail emailNotConfirmed(DeleteMyAccountUseCase.EmailNotConfirmedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "email-not-confirmed", "Correo no confirmado",
                "Para eliminar tu cuenta escribe el correo con el que iniciaste sesión. No se cambió nada.");
    }

    @ExceptionHandler(DeleteMyAccountUseCase.AccountNotDeletableException.class)
    ProblemDetail notDeletable(DeleteMyAccountUseCase.AccountNotDeletableException e) {
        return problem(HttpStatus.FORBIDDEN, "account-not-deletable", "Cuenta no eliminable",
                "Esta cuenta no se puede eliminar desde la aplicación. No se cambió nada.");
    }

    @ExceptionHandler(IdentityAccounts.UnavailableException.class)
    ProblemDetail identityUnavailable(IdentityAccounts.UnavailableException e) {
        // The message is a status or an exception class: a wrong secret or permission shows here.
        LOG.warn("Keycloak could not be asked before a deletion: {}", e.getMessage());
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "identity-unavailable", "Servicio no disponible",
                "No pudimos comprobar tu cuenta. No se cambió nada: inténtalo de nuevo en unos minutos.");
    }

    @ExceptionHandler(GetOrCreateDonorUseCase.AccountDeletedException.class)
    ProblemDetail accountDeleted(GetOrCreateDonorUseCase.AccountDeletedException e) {
        return problem(HttpStatus.GONE, "account-deleted", "Cuenta eliminada",
                "Eliminaste tu cuenta. Cierra la sesión; si quieres volver, inicia sesión de nuevo.");
    }

    /** A lock wait that timed out or a deadlock: the transaction was rolled back, so repeating is safe. */
    @ExceptionHandler({ConcurrencyFailureException.class, UncategorizedSQLException.class})
    ProblemDetail concurrentChange(DataAccessException e) {
        // Spring leaves PostgreSQL's lock timeout (55P03) uncategorized; any other such error stays a 500.
        if (e instanceof UncategorizedSQLException sql && !"55P03".equals(sql.getSQLException().getSQLState())) {
            throw sql;
        }
        return problem(HttpStatus.CONFLICT, "concurrent-change", "Cambio simultáneo",
                "Los datos cambiaban al mismo tiempo y no se guardó nada. Repite la operación.");
    }

    /** Names the fields, never the values: they are personal data. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalid(MethodArgumentNotValidException e) {
        ProblemDetail problem = invalidProfile();
        problem.setProperty("fields", e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getField).distinct().sorted().toList());
        return problem;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadable(HttpMessageNotReadableException e) {
        return invalidProfile();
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

    private static ProblemDetail invalidProfile() {
        return problem(HttpStatus.BAD_REQUEST, "invalid-profile", "Datos no válidos",
                "Revisa los datos del perfil.");
    }

    private static ProblemDetail problem(HttpStatus status, String type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("https://yawar.ec/problems/" + type));
        problem.setTitle(title);
        return problem;
    }
}
