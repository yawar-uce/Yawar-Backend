package ec.yawar.notifications.interfaces.rest;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.util.List;

/** The error body as it goes over the wire (RFC 7807), for the OpenAPI contract only. Never instantiated. */
@Schema(name = "Problem", description = "RFC 7807 problem details. `type` ends with the stable error code; `title` "
        + "and `detail` are user-facing Spanish text.")
record Problem(
        @Schema(format = "uri", requiredMode = RequiredMode.REQUIRED) String type,
        @Schema(requiredMode = RequiredMode.REQUIRED) String title,
        @Schema(requiredMode = RequiredMode.REQUIRED) int status,
        @Schema(requiredMode = RequiredMode.REQUIRED) String detail,
        String instance,
        List<String> fields,
        String code) {
}
