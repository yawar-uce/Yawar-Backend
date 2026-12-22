package ec.yawar.distribution.interfaces.rest;

import ec.yawar.distribution.application.RequestQueryService;
import ec.yawar.distribution.application.RequestService;
import ec.yawar.distribution.application.StaleRequestVersionException;
import ec.yawar.distribution.application.port.out.CallerHospital;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.RequestStatus;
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
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Blood requests: the hospital creates, cancels and follows its own; logistics dispatches, confirms the delivery and
 * can register a request on behalf of a hospital.
 * Roles are enforced by SecurityConfig; which hospital the caller belongs to is only ever asked to
 * {@link CallerHospital}. Writes answer before ms-inventory does, so they need {@code If-Match} and return 202.
 */
@RestController
@RequestMapping(RequestController.BASE)
@Tag(name = "Requests")
class RequestController {

    static final String BASE = "/api/v1/requests";
    static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private static final Pattern KEY_FORMAT = Pattern.compile("[A-Za-z0-9._:-]{8,64}");
    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

    private final RequestService requests;
    private final RequestQueryService queries;
    private final CallerHospital caller;
    private final Clock clock;

    RequestController(RequestService requests, RequestQueryService queries, CallerHospital caller, Clock clock) {
        this.requests = requests;
        this.queries = queries;
        this.caller = caller;
        this.clock = clock;
    }

    @PostMapping
    @Operation(operationId = "createRequest", summary = "Ask for blood units (hospital, or logistics on its behalf)",
            description = "Roles: hospital, logistics. The request is stored as PENDING for the hospital of the "
                    + "caller, or for the `hospitalCode` that logistics names, and its units are reserved in the "
                    + "background, by priority. `Idempotency-Key` is required: a repeat with the same key and the "
                    + "same body returns the stored request (202 again); the same key with another body answers 422 "
                    + "`idempotency-key-reused`.")
    @ApiResponse(responseCode = "202", description = "Accepted; `pendingStep` is null while it waits its turn",
            headers = {@Header(name = HttpHeaders.LOCATION, description = "Path of the request",
                    schema = @Schema(type = "string")),
                    @Header(name = HttpHeaders.ETAG, description = "Version", schema = @Schema(type = "string"))},
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = RequestResponse.class)))
    @ApiResponse(responseCode = "400", description = "`idempotency-key-required`, `idempotency-key-invalid` or "
            + "`invalid-request` (`fields` names the member; `code` is `unknown-hospital` when logistics names a "
            + "hospital that is not registered)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "Without the role (empty body), `hospital-site-missing`, "
            + "`hospital-site-invalid` or `hospital-not-allowed`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "`concurrent-change`: nothing was saved, repeat with the same key",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`idempotency-key-reused`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<RequestResponse> create(
            @Parameter(description = "Client-chosen key (8 to 64 characters of letters, digits and `. _ : -`; a UUID "
                    + "is fine), the same for every retry of one request", required = true,
                    schema = @Schema(type = "string", minLength = 8, maxLength = 64,
                            pattern = "^[A-Za-z0-9._:-]{8,64}$"))
            @RequestHeader(value = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody CreateRequest body) {
        HospitalCode hospital = caller.orderingFor(body.hospital());
        requireValidKey(idempotencyKey);
        DistributionRequest request = requests.create(body.toOrder(), hospital, idempotencyKey);
        return ResponseEntity.accepted().location(URI.create(BASE + "/" + request.id()))
                .eTag(ETags.of(request.version()))
                .body(RequestResponse.from(request, clock.instant()));
    }

    @GetMapping
    @Operation(operationId = "listRequests", summary = "Requests, filtered and paged",
            description = "Roles: hospital, logistics, administrator, auditor. A hospital gets only its own, the newest "
                    + "first. Staff get every hospital's as a work queue: EMERGENCY, URGENT, ROUTINE and, inside each "
                    + "one, the oldest first. Filters combine with AND; `status` can be repeated.")
    @ApiResponse(responseCode = "200", description = "One page of requests",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = RequestPageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`; `fields` names the parameter",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "Without the role (empty body), `hospital-site-missing` or "
            + "`hospital-site-invalid`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    RequestPageResponse list(
            @Parameter(description = "Only these statuses; repeat the parameter for several")
            @RequestParam(required = false) List<RequestStatus> status,
            @Parameter(description = "Only this priority") @RequestParam(required = false) Priority priority,
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000)
            int page,
            @Parameter(description = "Requests per page, 1 to 50") @RequestParam(defaultValue = "20") @Min(1)
            @Max(RequestQueryService.MAX_PAGE_SIZE) int size) {
        return RequestPageResponse.from(queries.list(status, priority, page, size), clock.instant());
    }

    @GetMapping("/{id}")
    @Operation(operationId = "getRequest", summary = "One request",
            description = "Roles: hospital (its own), logistics, administrator, auditor. The ETag is the version to "
                    + "send in `If-Match`.")
    @ApiResponse(responseCode = "200", description = "The request",
            headers = @Header(name = HttpHeaders.ETAG, description = "Version", schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = RequestResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "Without the role (empty body), `hospital-site-missing` or "
            + "`hospital-site-invalid`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "404", description = "`request-not-found`, also for one of another hospital",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<RequestResponse> one(@PathVariable UUID id) {
        DistributionRequest request = queries.one(id);
        return ResponseEntity.ok().eTag(ETags.of(request.version()))
                .body(RequestResponse.from(request, clock.instant()));
    }

    @GetMapping("/{id}/history")
    @Operation(operationId = "getRequestHistory", summary = "The timeline of one request",
            description = "Roles: hospital (its own), logistics, administrator, auditor. One entry per change of "
                    + "status, oldest first: from which status to which, why, who and when.")
    @ApiResponse(responseCode = "200", description = "One page of the timeline",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = RequestHistoryResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`; `fields` names the parameter",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "Without the role (empty body), `hospital-site-missing` or "
            + "`hospital-site-invalid`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "404", description = "`request-not-found`, also for one of another hospital",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    RequestHistoryResponse history(@PathVariable UUID id,
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000)
            int page,
            @Parameter(description = "Entries per page, 1 to 50") @RequestParam(defaultValue = "50") @Min(1)
            @Max(RequestQueryService.MAX_PAGE_SIZE) int size) {
        return RequestHistoryResponse.from(id, queries.history(id, page, size));
    }

    @PostMapping("/{id}/cancel")
    @Operation(operationId = "cancelRequest", summary = "Cancel a request (hospital)",
            description = "Role: hospital, its own requests. Only PENDING or RESERVED, and not while a dispatch is "
                    + "being confirmed. The units go back to the stock.")
    @ApiResponse(responseCode = "200", description = "The request, CANCELLED",
            headers = @Header(name = HttpHeaders.ETAG, description = "New version",
                    schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = RequestResponse.class)))
    @WriteProblems
    ResponseEntity<RequestResponse> cancel(@PathVariable UUID id,
            @Parameter(description = "ETag of the version being changed", required = true)
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        HospitalCode hospital = caller.required();
        DistributionRequest request = requests.cancel(id, hospital, version(ifMatch));
        return ResponseEntity.ok().eTag(ETags.of(request.version()))
                .body(RequestResponse.from(request, clock.instant()));
    }

    @PostMapping("/{id}/dispatch")
    @Operation(operationId = "dispatchRequest", summary = "Send the reserved units to the hospital (logistics)",
            description = "Role: logistics. Only RESERVED. It stays RESERVED with `pendingStep` DISPATCH until "
                    + "ms-inventory confirms; then it is DISPATCHED.")
    @ApiResponse(responseCode = "202", description = "Asked for; the request with `pendingStep` DISPATCH",
            headers = @Header(name = HttpHeaders.ETAG, description = "New version",
                    schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = RequestResponse.class)))
    @WriteProblems
    ResponseEntity<RequestResponse> dispatch(@PathVariable UUID id,
            @Parameter(description = "ETag of the version being changed", required = true)
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return accepted(requests.dispatch(id, version(ifMatch)));
    }

    @PostMapping("/{id}/deliver")
    @Operation(operationId = "deliverRequest", summary = "Confirm that the hospital received the units (logistics)",
            description = "Role: logistics. Only DISPATCHED. It stays DISPATCHED with `pendingStep` DELIVER until "
                    + "ms-inventory confirms; then it is DELIVERED.")
    @ApiResponse(responseCode = "202", description = "Asked for; the request with `pendingStep` DELIVER",
            headers = @Header(name = HttpHeaders.ETAG, description = "New version",
                    schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = RequestResponse.class)))
    @WriteProblems
    ResponseEntity<RequestResponse> deliver(@PathVariable UUID id,
            @Parameter(description = "ETag of the version being changed", required = true)
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return accepted(requests.deliver(id, version(ifMatch)));
    }

    private ResponseEntity<RequestResponse> accepted(DistributionRequest request) {
        return ResponseEntity.accepted().eTag(ETags.of(request.version()))
                .body(RequestResponse.from(request, clock.instant()));
    }

    /** 428 without the header; a value that is not {@code "<version>"} can match no version, so 412. */
    private static long version(String ifMatch) {
        return ETags.required(ifMatch).orElseThrow(StaleRequestVersionException::new);
    }

    private static void requireValidKey(String key) {
        if (key == null || key.isBlank()) {
            throw ProblemExceptionHandler.idempotencyKeyRequired();
        }
        if (!KEY_FORMAT.matcher(key).matches()) {
            throw ProblemExceptionHandler.idempotencyKeyInvalid();
        }
    }
}
