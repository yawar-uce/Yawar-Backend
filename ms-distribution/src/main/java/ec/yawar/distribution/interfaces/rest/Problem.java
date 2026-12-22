package ec.yawar.distribution.interfaces.rest;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.util.List;

/**
 * The error body exactly as it goes over the wire (RFC 7807, {@code application/problem+json}), written down for the
 * OpenAPI contract only: the handlers build Spring's {@code ProblemDetail}. Never instantiated.
 *
 * <p>{@code type} is the stable code (the last path segment, in English); {@code title} and {@code detail} are
 * user-facing text in Spanish, for the Spanish UI. Texts are fixed: they never echo ids or other request data.
 */
@Schema(name = "Problem", description = "RFC 7807 problem details. `type` ends with the stable error code; `title` "
        + "and `detail` are user-facing Spanish text.")
record Problem(
        @Schema(description = "URI whose last segment is the error code, e.g. `invalid-request-transition`",
                format = "uri", example = "https://yawar.ec/problems/invalid-request-transition",
                requiredMode = RequiredMode.REQUIRED) String type,
        @Schema(description = "Short title (Spanish)", requiredMode = RequiredMode.REQUIRED) String title,
        @Schema(description = "HTTP status code", format = "int32", example = "409",
                requiredMode = RequiredMode.REQUIRED) int status,
        @Schema(description = "Explanation of this occurrence (Spanish)", requiredMode = RequiredMode.REQUIRED)
        String detail,
        @Schema(description = "Path of the request", example = "/api/v1/requests") String instance,
        @ArraySchema(arraySchema = @Schema(description = "`invalid-request` only: names of the invalid fields or "
                + "parameters, sorted"), schema = @Schema(type = "string")) List<String> fields,
        @Schema(description = "`invalid-request` only, when there is a more precise reason: `unknown-hospital`")
        String code,
        @Schema(description = "`invalid-request-transition` only: the current status of the request") String from,
        @Schema(description = "`invalid-request-transition` only: the status that was asked for") String to,
        @Schema(description = "`saga-step-in-progress` only: the step that is being waited for")
        String pendingStep) {
}
