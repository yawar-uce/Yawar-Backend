package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.application.ThresholdService;
import ec.yawar.inventory.application.port.out.StockRepository.StaleThresholdsVersionException;
import ec.yawar.inventory.domain.StockThresholds;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Minimum stock by blood type and site (RF-23, HU-22). Reading: staff; replacing: administrator only. */
@RestController
@RequestMapping("/api/v1/thresholds")
@Tag(name = "Thresholds")
class ThresholdController {

    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

    private final ThresholdService thresholds;

    ThresholdController(ThresholdService thresholds) {
        this.thresholds = thresholds;
    }

    @GetMapping
    @Operation(operationId = "getThresholds", summary = "The stock thresholds",
            description = "Roles: logistics, administrator, auditor. The most specific rule wins: bank and blood "
                    + "type, then blood type for every bank, then the default.")
    @ApiResponse(responseCode = "200", description = "The thresholds",
            headers = @Header(name = HttpHeaders.ETAG, description = "Version, e.g. \"0\"",
                    schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ThresholdsDto.Response.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has none of the roles; empty body",
            content = @Content)
    ResponseEntity<ThresholdsDto.Response> get() {
        return respond(thresholds.get());
    }

    @PutMapping
    @Operation(operationId = "replaceThresholds", summary = "Replace the stock thresholds (administrator)",
            description = "Role: administrator. Replaces the whole configuration. Every stock is compared with the "
                    + "new minimums at once, so `inventory.stock.critical` is published for a stock that is now "
                    + "below its minimum. Send the ETag of the last read in `If-Match`.")
    @ApiResponse(responseCode = "200", description = "The stored thresholds",
            headers = @Header(name = HttpHeaders.ETAG, description = "New version",
                    schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ThresholdsDto.Response.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: a value is missing, malformed or out of "
            + "range; `fields` names it",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the administrator role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "409", description = "`concurrent-change`: repeat the request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "412", description = "`stale-thresholds`: `If-Match` is not the current version",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`invalid-thresholds`: two rules for the same bank and blood "
            + "type (see `reason`)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "428", description = "`if-match-required`: `If-Match` is missing",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<ThresholdsDto.Response> replace(
            @Parameter(description = "ETag of the version being replaced", required = true)
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody ThresholdsDto.Request request) {
        long version = ETags.required(ifMatch).orElseThrow(StaleThresholdsVersionException::new);
        return respond(thresholds.replace(version, request.defaultMinimum(), request.toRules()));
    }

    private static ResponseEntity<ThresholdsDto.Response> respond(StockThresholds stored) {
        return ResponseEntity.ok().eTag(ETags.of(stored.version())).body(ThresholdsDto.Response.from(stored));
    }
}
