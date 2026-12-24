package ec.yawar.traceability.interfaces.rest;

import ec.yawar.traceability.application.chain.UnitChains;
import ec.yawar.traceability.application.query.Page;
import ec.yawar.traceability.application.query.UnitQueries;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The chain of the blood units. SecurityConfig checks the roles; what each one sees of the donor is in {@link Reader}. */
@RestController
@RequestMapping("/api/v1/traceability/units")
@Tag(name = "Units")
class UnitController {

    private static final String PROBLEM = "application/problem+json";

    private final UnitQueries queries;
    private final UnitChains chains;

    UnitController(UnitQueries queries, UnitChains chains) {
        this.queries = queries;
        this.chains = chains;
    }

    @GetMapping
    @Operation(operationId = "searchUnits", summary = "Units, by unit, donation, request or donor",
            description = "Roles: logistics, auditor, administrator; the filter `donorId` only auditor and administrator.")
    @ApiResponse(responseCode = "200", description = "One page of units", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = UnitPageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "Without the role (empty body) or `donor-filter-not-allowed`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    UnitPageResponse search(
            @Parameter(description = "Only this unit") @RequestParam(required = false) UUID unitId,
            @Parameter(description = "Only the units of this donation") @RequestParam(required = false) UUID donationId,
            @Parameter(description = "Only the units that were ever reserved for this request")
            @RequestParam(required = false) UUID requestId,
            @Parameter(description = "Only the units of this donor (auditor and administrator)")
            @RequestParam(required = false) UUID donorId,
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000)
            int page,
            @Parameter(description = "Items per page, 1 to 50") @RequestParam(defaultValue = "20") @Min(1)
            @Max(Page.MAX_SIZE) int size,
            @Parameter(hidden = true) Authentication caller) {
        Reader reader = Reader.of(caller);
        if (donorId != null && !reader.seesTheDonor()) {
            throw ProblemExceptionHandler.donorFilterNotAllowed();
        }
        return UnitPageResponse.from(
                queries.search(new UnitQueries.Filter(unitId, donationId, requestId, donorId), page, size), reader);
    }

    @GetMapping("/{id}")
    @Operation(operationId = "getUnitChain", summary = "The whole chain of one unit",
            description = "Roles: logistics, auditor, administrator. Logistics get it without `donorId`.")
    @ApiResponse(responseCode = "200", description = "The chain", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = UnitChainResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "Without the role; empty body", content = @Content)
    @ApiResponse(responseCode = "404", description = "`unit-not-found`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    UnitChainResponse chain(@Parameter(description = "Id of the unit") @PathVariable UUID id,
            @Parameter(hidden = true) Authentication caller) {
        return UnitChainResponse.from(chains.find(id).orElseThrow(ProblemExceptionHandler::unitNotFound),
                Reader.of(caller));
    }
}
