package ec.yawar.analytics.interfaces.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** The problems no rule of the service explains, with the fixed texts of docs/openapi/ms-analytics.yaml. */
class ProblemsTest {

    @Test
    void anUnknownPathIsNotFound() {
        assertProblem(ProblemExceptionHandler.generic(HttpStatus.NOT_FOUND), "not-found", "No encontrado",
                "La dirección solicitada no existe.");
    }

    @Test
    void anUnknownMethodIsNotAllowed() {
        assertProblem(ProblemExceptionHandler.generic(HttpStatus.METHOD_NOT_ALLOWED), "method-not-allowed",
                "Método no permitido", "Esa operación no existe para esta dirección.");
    }

    @Test
    void anotherBodyTypeIsNotSupported() {
        assertProblem(ProblemExceptionHandler.generic(HttpStatus.UNSUPPORTED_MEDIA_TYPE), "unsupported-media-type",
                "Formato no admitido", "Envía el cuerpo de la solicitud como application/json.");
    }

    @Test
    void anUnexpectedFailureSaysNothingOfItself() {
        assertProblem(ProblemExceptionHandler.generic(HttpStatus.INTERNAL_SERVER_ERROR), "internal-error",
                "Error interno", "Ocurrió un error inesperado. Inténtalo de nuevo más tarde.");
    }

    @Test
    void aStatusWithoutACodeOfItsOwnHasNoType() {
        ProblemDetail problem = ProblemExceptionHandler.generic(HttpStatus.GATEWAY_TIMEOUT);

        assertThat(problem.getStatus()).isEqualTo(504);
        assertThat(problem.getType()).isIn(null, URI.create("about:blank"));
    }

    private static void assertProblem(ProblemDetail problem, String code, String title, String detail) {
        assertThat(problem.getType()).isEqualTo(URI.create("https://yawar.ec/problems/" + code));
        assertThat(problem.getTitle()).isEqualTo(title);
        assertThat(problem.getDetail()).isEqualTo(detail);
        assertThat(problem.getProperties()).isNull();
    }
}
