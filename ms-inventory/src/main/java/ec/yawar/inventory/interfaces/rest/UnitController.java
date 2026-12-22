package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.application.InventoryQueryService;
import ec.yawar.inventory.application.UnitLifecycleService;
import ec.yawar.inventory.application.port.out.BloodUnitRepository.StaleUnitVersionException;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Blood units for staff (HU-19, HU-20): list, detail, release from quarantine and the manual state change. Roles are
 * enforced by SecurityConfig. Writes need {@code If-Match} with the ETag of the unit ({@code "<version>"}).
 */
@RestController
@RequestMapping("/api/v1/units")
@Tag(name = "Units")
class UnitController {

    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

    private final InventoryQueryService queries;
    private final UnitLifecycleService lifecycle;

    UnitController(InventoryQueryService queries, UnitLifecycleService lifecycle) {
        this.queries = queries;
        this.lifecycle = lifecycle;
    }

    @GetMapping
    @Operation(operationId = "listUnits", summary = "Units, filtered and paged",
            description = "Roles: logistics, administrator, auditor. Every filter is optional and they combine "
                    + "with AND. Ordered by expiry (the unit that expires first first), then id. "
                    + "`expiringWithinDays` keeps the units whose expiry is before now + N days and that are not "
                    + "DELIVERED or DISCARDED (already expired ones included).")
    @ApiResponse(responseCode = "200", description = "One page of units",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = UnitPageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: a filter, page or size is malformed or "
            + "out of range; `fields` names it",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has none of the roles; empty body",
            content = @Content)
    UnitPageResponse list(
            @Parameter(description = "Only this blood type") @RequestParam(required = false) BloodType bloodType,
            @Parameter(description = "Only this component") @RequestParam(required = false) Component component,
            @Parameter(description = "Only this status") @RequestParam(required = false) UnitStatus status,
            @Parameter(description = "Only this bank") @RequestParam(required = false) UUID bankId,
            @Parameter(description = "Only units that expire within this many days, 0 to 365")
            @RequestParam(required = false) @Min(0) @Max(InventoryQueryService.MAX_EXPIRING_DAYS)
            Integer expiringWithinDays,
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000)
            int page,
            @Parameter(description = "Units per page, 1 to 50") @RequestParam(defaultValue = "20") @Min(1)
            @Max(InventoryQueryService.MAX_PAGE_SIZE) int size) {
        return UnitPageResponse.from(
                queries.units(bloodType, component, status, bankId, expiringWithinDays, page, size), queries.now());
    }

    @GetMapping("/{id}")
    @Operation(operationId = "getUnit", summary = "One unit",
            description = "Roles: logistics, administrator, auditor. The ETag is the version to send in If-Match.")
    @ApiResponse(responseCode = "200", description = "The unit",
            headers = @Header(name = HttpHeaders.ETAG, description = "Unit version, e.g. \"0\"",
                    schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = UnitResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has none of the roles; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`unit-not-found`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<UnitResponse> one(@PathVariable UUID id) {
        return respond(queries.unit(id));
    }

    @GetMapping("/{id}/history")
    @Operation(operationId = "getUnitHistory", summary = "Every change of state of one unit",
            description = "Roles: logistics, administrator, auditor. One entry per change of state, oldest first: "
                    + "from which status to which, who did it and when. The entry of a discard carries its reason "
                    + "and note, so its `at` is the date of the discard.")
    @ApiResponse(responseCode = "200", description = "One page of the history",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = UnitHistoryResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID, or page or size is "
            + "out of range; `fields` names it",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has none of the roles; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`unit-not-found`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    UnitHistoryResponse history(@PathVariable UUID id,
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000)
            int page,
            @Parameter(description = "Entries per page, 1 to 50") @RequestParam(defaultValue = "50") @Min(1)
            @Max(InventoryQueryService.MAX_PAGE_SIZE) int size) {
        return UnitHistoryResponse.from(id, queries.unitHistory(id, page, size));
    }

    @PatchMapping("/{id}/state")
    @Operation(operationId = "changeUnitState", summary = "Quarantine or discard a unit (logistics)",
            description = "Role: logistics. QUARANTINE blocks an AVAILABLE or RESERVED unit; DISCARDED discards a "
                    + "unit that is not DELIVERED or DISCARDED and needs `reason` (HU-20). A RESERVED unit takes "
                    + "its reservation with it: the other units of that reservation go back to AVAILABLE. Send the "
                    + "ETag of the last read in `If-Match`; only the strong single form `\"<version>\"` matches.")
    @ApiResponse(responseCode = "200", description = "The unit in its new state",
            headers = @Header(name = HttpHeaders.ETAG, description = "New version",
                    schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = UnitResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: malformed id or body; `fields` names it",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the logistics role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`unit-not-found`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "`invalid-unit-transition` (the unit cannot go to that status "
            + "from its current one; see `from` and `to`) or `concurrent-change` (repeat the request)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "412", description = "`stale-unit`: `If-Match` is not the current version; read "
            + "the unit again",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`discard-reason-required` (DISCARDED without a reason, or "
            + "with EXPIRED) or `state-not-settable` (a status other than QUARANTINE or DISCARDED)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "428", description = "`if-match-required`: `If-Match` is missing",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<UnitResponse> changeState(@PathVariable UUID id,
            @Parameter(description = "ETag of the version being changed", required = true)
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody ChangeUnitStateRequest request) {
        long version = version(ifMatch);
        return respond(lifecycle.changeState(id, version, request.status(), request.reason(), request.note()));
    }

    @PostMapping("/{id}/release")
    @Operation(operationId = "releaseUnit", summary = "Release a unit from quarantine (logistics)",
            description = "Role: logistics. QUARANTINE → AVAILABLE. The first release must confirm the blood type "
                    + "(a unit is created without one); `fridgeId` records where the unit is kept. Publishes "
                    + "`inventory.unit.available`. Send the ETag of the last read in `If-Match`.")
    @ApiResponse(responseCode = "200", description = "The unit, AVAILABLE",
            headers = @Header(name = HttpHeaders.ETAG, description = "New version",
                    schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = UnitResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: malformed id or body",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the logistics role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`unit-not-found`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "`invalid-unit-transition` (the unit is not in QUARANTINE) or "
            + "`concurrent-change` (repeat the request)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "412", description = "`stale-unit`: `If-Match` is not the current version",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`blood-type-required` (no blood type confirmed yet) or "
            + "`unit-expired` (the unit is past its expiry)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "428", description = "`if-match-required`: `If-Match` is missing",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<UnitResponse> release(@PathVariable UUID id,
            @Parameter(description = "ETag of the version being released", required = true)
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody ReleaseUnitRequest request) {
        long version = version(ifMatch);
        return respond(lifecycle.release(id, version, request.bloodType(), request.fridgeId()));
    }

    /** 428 without the header; a value that is not {@code "<version>"} can match no version, so 412. */
    private static long version(String ifMatch) {
        return ETags.required(ifMatch).orElseThrow(StaleUnitVersionException::new);
    }

    private ResponseEntity<UnitResponse> respond(BloodUnit unit) {
        return ResponseEntity.ok().eTag(ETags.of(unit.version())).body(UnitResponse.from(unit, queries.now()));
    }
}
