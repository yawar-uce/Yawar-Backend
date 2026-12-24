package ec.yawar.traceability.interfaces.rest;

import com.fasterxml.jackson.annotation.JsonInclude;
import ec.yawar.traceability.application.query.Page;
import ec.yawar.traceability.application.query.UnitQueries.UnitSummary;
import ec.yawar.traceability.domain.chain.UnitChain;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** One page of units. */
@Schema(name = "UnitPage")
record UnitPageResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) List<Item> items,
        @Schema(description = "Page number, from 0", requiredMode = RequiredMode.REQUIRED) int page,
        @Schema(description = "Requested page size", requiredMode = RequiredMode.REQUIRED) int size,
        @Schema(description = "Units that match the filters", requiredMode = RequiredMode.REQUIRED) long totalItems,
        @Schema(requiredMode = RequiredMode.REQUIRED) int totalPages) {

    @Schema(name = "UnitSummary", description = "One unit in a list")
    record Item(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID unitId,
            @Schema(types = {"string", "null"}, format = "uuid") UUID donationId,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            @Schema(description = "Pseudonymous id of the donor. Absent for logistics", types = {"string", "null"},
                    format = "uuid") Optional<UUID> donorId,
            @Schema(types = {"string", "null"}) String component,
            @Schema(types = {"string", "null"}) String bloodType,
            @Schema(requiredMode = RequiredMode.REQUIRED) UnitChain.State state,
            @Schema(types = {"string", "null"}) String stateReason,
            @Schema(types = {"string", "null"}) String hospitalCode,
            @Schema(types = {"string", "null"}, format = "uuid") UUID requestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean complete,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<UnitChain.MissingLink> missingLinks,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant lastEventAt) {
    }

    static UnitPageResponse from(Page<UnitSummary> page, Reader reader) {
        return new UnitPageResponse(page.items().stream().map(u -> new Item(u.unitId(), u.donationId(),
                reader.donor(u.donorId()), u.component(), u.bloodType(), u.state(), u.stateReason(), u.hospitalCode(),
                u.requestId(), u.missingLinks().isEmpty(), u.missingLinks(), u.lastEventAt())).toList(),
                page.page(), page.size(), page.totalItems(), page.totalPages());
    }
}
