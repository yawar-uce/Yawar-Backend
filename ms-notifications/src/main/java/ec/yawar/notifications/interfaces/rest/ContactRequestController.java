package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.request.ContactRequests;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Asks a donor to contact the blood bank, without a reason and without a free text. */
@RestController
@RequestMapping("/api/v1/notifications/contact-requests")
@Tag(name = "Contact requests")
@ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
@ApiResponse(responseCode = "403", description = "Not an administrator; empty body", content = @Content)
class ContactRequestController {

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{8,64}");

    private final ContactRequests requests;

    ContactRequestController(ContactRequests requests) {
        this.requests = requests;
    }

    @Schema(name = "CreateContactRequest")
    record CreateContactRequest(@NotNull @Schema(requiredMode = RequiredMode.REQUIRED) UUID donorId) {
    }

    @PostMapping
    @Operation(operationId = "createContactRequest", summary = "Ask a donor to contact the blood bank",
            description = "Role: administrator. A fixed text, never a reason. A repeat with the same key and donor "
                    + "returns the stored request and sends nothing.")
    @ApiResponse(responseCode = "201", description = "Stored; the message goes out in the background",
            content = @Content(mediaType = "application/json",
                    schema = @Schema(implementation = ContactRequestPageResponse.Item.class)))
    @ApiResponse(responseCode = "400", description = "`idempotency-key-required`, `idempotency-key-invalid` or "
            + "`invalid-request`", content = @Content(mediaType = "application/problem+json",
            schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "404", description = "`donor-not-found`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "`donor-not-reachable`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`idempotency-key-reused`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    ResponseEntity<ContactRequestPageResponse.Item> create(@Parameter(hidden = true) JwtAuthenticationToken user,
            @Parameter(required = true) @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody CreateContactRequest body) {
        if (key == null || key.isBlank()) {
            throw ProblemExceptionHandler.idempotencyKeyRequired();
        }
        if (!KEY.matcher(key).matches()) {
            throw ProblemExceptionHandler.idempotencyKeyInvalid();
        }
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ContactRequestPageResponse.Item.from(
                        requests.ask(body.donorId(), user.getToken().getSubject(), key)));
    }

    @GetMapping
    @Operation(operationId = "listContactRequests", summary = "Requests already made to a donor, and whether the donor "
            + "can be reached", description = "Role: administrator. The newest first.")
    @ApiResponse(responseCode = "200", description = "One page of requests", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = ContactRequestPageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    ResponseEntity<ContactRequestPageResponse> list(@RequestParam UUID donorId,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ContactRequestPageResponse.from(donorId,
                requests.reachability(donorId), requests.page(donorId, page, size)));
    }
}
