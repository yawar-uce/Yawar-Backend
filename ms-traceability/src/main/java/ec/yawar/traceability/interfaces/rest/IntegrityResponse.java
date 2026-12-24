package ec.yawar.traceability.interfaces.rest;

import ec.yawar.traceability.domain.ledger.IntegrityReport;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;

/** Result of one check of the hash chain. */
@Schema(name = "IntegrityReport")
record IntegrityResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) boolean valid,
        @Schema(requiredMode = RequiredMode.REQUIRED) boolean finished,
        @Schema(requiredMode = RequiredMode.REQUIRED) long checkedRows,
        @Schema(requiredMode = RequiredMode.REQUIRED) long lastPosition,
        @Schema(types = {"integer", "null"}, format = "int64") Long nextPosition,
        @Schema(types = {"integer", "null"}, format = "int64") Long firstBrokenPosition,
        @Schema(types = {"string", "null"}) IntegrityReport.Reason reason,
        @Schema(requiredMode = RequiredMode.REQUIRED) Instant checkedAt) {

    static IntegrityResponse from(IntegrityReport r, Instant now) {
        return new IntegrityResponse(r.valid(), r.finished(), r.checkedRows(), r.lastPosition(), r.nextPosition(),
                r.firstBrokenPosition(), r.reason(), now);
    }
}
