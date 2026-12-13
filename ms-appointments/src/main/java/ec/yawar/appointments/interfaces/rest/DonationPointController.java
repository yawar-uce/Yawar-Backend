package ec.yawar.appointments.interfaces.rest;

import ec.yawar.appointments.application.CreatePointUseCase;
import ec.yawar.appointments.application.GetPointUseCase;
import ec.yawar.appointments.application.ListPointsUseCase;
import ec.yawar.appointments.application.PointView;
import ec.yawar.appointments.application.UpdatePointUseCase;
import ec.yawar.appointments.domain.PointId;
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
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Donation points (HU-03, YAW-238). Roles are enforced by SecurityConfig; here only the staff/not-staff difference
 * that decides which points a caller may see.
 */
@RestController
@RequestMapping("/api/v1/donation-points")
@Tag(name = "Donation points")
class DonationPointController {

    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

    private final ListPointsUseCase list;
    private final GetPointUseCase get;
    private final CreatePointUseCase create;
    private final UpdatePointUseCase update;

    DonationPointController(ListPointsUseCase list, GetPointUseCase get, CreatePointUseCase create,
            UpdatePointUseCase update) {
        this.list = list;
        this.get = get;
        this.create = create;
        this.update = update;
    }

    @GetMapping
    @Operation(operationId = "listDonationPoints", summary = "Donation points open for booking, with their free slots",
            description = "Any authenticated user (HU-03). Fixed points and temporary drives that are ACTIVE and whose "
                    + "validity has not ended (a drive is listed from its creation, so it can be booked in advance); a "
                    + "closed point is never listed. Each point carries its schedule and the slots with free places of "
                    + "the next days (7 by default). Ordered by name; at most 50 per page.")
    @ApiResponse(responseCode = "200", description = "One page of points",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = PointPageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: page or size out of range",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    PointPageResponse list(
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @Parameter(description = "Points per page, 1 to 50") @RequestParam(defaultValue = "20") @Min(1) @Max(ListPointsUseCase.MAX_PAGE_SIZE) int size) {
        return PointPageResponse.from(list.execute(page, size));
    }

    @GetMapping("/{id}")
    @Operation(operationId = "getDonationPoint", summary = "One donation point with its free slots",
            description = "Any authenticated user sees a point that is open for booking; staff (recruitment, "
                    + "administrator) also see closed and expired ones. For everybody else those answer 404. "
                    + "The ETag is the version to send in If-Match when editing.")
    @ApiResponse(responseCode = "200", description = "The point",
            headers = @Header(name = HttpHeaders.ETAG, description = "Point version, e.g. \"0\"", schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = PointResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`point-not-found`: no such point, or it is not visible to the caller",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<PointResponse> one(Authentication authentication, @PathVariable UUID id) {
        PointView view = get.execute(new PointId(id), isStaff(authentication));
        return ResponseEntity.ok().eTag(etag(view)).body(PointResponse.from(view));
    }

    @PostMapping
    @Operation(operationId = "createDonationPoint", summary = "Create a donation point (recruitment, administrator)",
            description = "Creates a fixed point or a temporary drive with its weekly schedule and capacity per slot, and "
                    + "generates its slots at once, so it appears in the list immediately.")
    @ApiResponse(responseCode = "201", description = "Created",
            headers = {@Header(name = HttpHeaders.LOCATION, description = "URL of the new point", schema = @Schema(type = "string")),
                    @Header(name = HttpHeaders.ETAG, description = "Point version", schema = @Schema(type = "string"))},
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = PointResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: a value is missing or malformed; the body names the fields",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has neither the recruitment nor the administrator role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "422", description = "`invalid-point`: the data breaks a business rule (see `reason`), "
            + "for example a drive whose validTo is before today",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<PointResponse> create(@Valid @RequestBody CreatePointRequest request) {
        PointView view = create.execute(request.toData());
        URI location = URI.create("/api/v1/donation-points/" + view.point().getId());
        return ResponseEntity.created(location).eTag(etag(view)).body(PointResponse.from(view));
    }

    @PutMapping("/{id}")
    @Operation(operationId = "updateDonationPoint", summary = "Edit or close a donation point (recruitment, administrator)",
            description = "Replaces the editable data and regenerates the free future slots: slots with bookings are "
                    + "kept, so an edit honours the existing appointments. With `status` CLOSED the point is closed "
                    + "for good and no longer offered, and every future BOOKED appointment of the point is cancelled "
                    + "with `cancelReason` POINT_CLOSED (the donor sees it in `GET /appointments/me`). When the point is already CLOSED and the request says CLOSED, the body is "
                    + "ignored and 200 is returned with the point as it is, whatever `If-Match` says. Send the ETag of "
                    + "the last read in `If-Match`; only the strong single form `\"<version>\"` matches (`*`, weak "
                    + "validators and lists answer 412).")
    @ApiResponse(responseCode = "200", description = "The saved point",
            headers = @Header(name = HttpHeaders.ETAG, description = "New version", schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = PointResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: a value is missing or malformed; the body names the fields",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has neither the recruitment nor the administrator role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`point-not-found`: no such point",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "`concurrent-change`: the data was being changed at the same time; nothing saved, repeat the request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "412", description = "`stale-point`: `If-Match` is not the current version, or not the strong single ETag of this API; read the point again",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`point-closed` (a closed point cannot be edited) or `invalid-point` (see `reason`, for example "
                    + "a drive whose validTo is before today)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "428", description = "`if-match-required`: `If-Match` is missing",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<PointResponse> update(@PathVariable UUID id,
            @Parameter(description = "ETag of the version being edited", required = true)
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody UpdatePointRequest request) {
        if (ifMatch == null || ifMatch.isBlank()) {
            ProblemDetail problem = ProblemExceptionHandler.problem(HttpStatus.PRECONDITION_REQUIRED,
                    "if-match-required", "Falta If-Match", "Envía en If-Match la versión que estás editando.");
            throw new ErrorResponseException(HttpStatus.PRECONDITION_REQUIRED, problem, null);
        }
        PointView view = update.execute(new PointId(id), version -> strongMatch(ifMatch, version),
                request.toData(), request.closes());
        return ResponseEntity.ok().eTag(etag(view)).body(PointResponse.from(view));
    }

    private static String etag(PointView view) {
        return "\"" + view.point().getVersion() + "\"";
    }

    /**
     * Only the strong single form {@code "<version>"}, as in the appointments API. {@code *}, weak validators, lists
     * and anything else do not match, so the use case answers 412: nothing is guessed from a value it cannot compare.
     */
    private static boolean strongMatch(String header, long version) {
        return header.trim().equals("\"" + version + "\"");
    }

    private static boolean isStaff(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_recruitment") || a.getAuthority().equals("ROLE_administrator"));
    }
}
