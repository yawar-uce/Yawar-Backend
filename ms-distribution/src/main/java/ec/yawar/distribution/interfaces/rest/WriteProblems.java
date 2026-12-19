package ec.yawar.distribution.interfaces.rest;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** The refusals that cancel, dispatch and deliver share, for the OpenAPI contract. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
@ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
@ApiResponse(responseCode = "403", description = "Without the role (empty body); for a hospital also "
        + "`hospital-site-missing` or `hospital-site-invalid`",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
@ApiResponse(responseCode = "404", description = "`request-not-found`, also for one of another hospital",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
@ApiResponse(responseCode = "409", description = "`invalid-request-transition` (see `from` and `to`), "
        + "`saga-step-in-progress` (see `pendingStep`) or `concurrent-change` (repeat the request)",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
@ApiResponse(responseCode = "412", description = "`stale-request`: `If-Match` is not the current version",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
@ApiResponse(responseCode = "428", description = "`if-match-required`: `If-Match` is missing",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
@interface WriteProblems {
}
