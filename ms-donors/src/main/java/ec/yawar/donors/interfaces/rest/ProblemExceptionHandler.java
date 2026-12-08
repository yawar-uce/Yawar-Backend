package ec.yawar.donors.interfaces.rest;

import ec.yawar.donors.application.BloodTypeCorrectionUseCase;
import ec.yawar.donors.application.ConfirmBloodTypeUseCase;
import ec.yawar.donors.application.ConsentRequiredException;
import ec.yawar.donors.application.DonorNotFoundException;
import ec.yawar.donors.application.StaleProfileException;
import ec.yawar.donors.domain.BloodTypeConfirmedException;
import ec.yawar.donors.domain.ConsentNotRevocableException;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** RFC 7807 mapping of the domain errors of this service. Deliberately not a catch-all. */
@RestControllerAdvice
class ProblemExceptionHandler {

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
