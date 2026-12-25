package ec.yawar.analytics.interfaces.rest;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/** The errors of the contract as {@code application/problem+json}. */
class ProblemExceptionHandler {

    static ProblemDetail generic(HttpStatusCode status) {
        return ProblemDetail.forStatus(status);
    }
}
