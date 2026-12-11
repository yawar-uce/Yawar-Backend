package ec.yawar.coldchain.interfaces.rest;

import ec.yawar.coldchain.application.FridgeReadingsUseCase;
import ec.yawar.coldchain.application.FridgeReadingsUseCase.InvalidReadingsQueryException;
import ec.yawar.coldchain.application.FridgeReadingsUseCase.Period;
import ec.yawar.coldchain.application.FridgeRepository.FridgePage;
import ec.yawar.coldchain.application.FridgeRepository.FridgeSummary;
import ec.yawar.coldchain.application.FridgeRepository.Registration;
import ec.yawar.coldchain.application.ListFridgesUseCase;
import ec.yawar.coldchain.application.RegisterFridgeUseCase;
import ec.yawar.coldchain.domain.Component;
import ec.yawar.coldchain.domain.Fridge;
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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Fridges of the cold chain (HU-13, YAW-242). SecurityConfig lets only the role logistics in (a donor gets 403 here and
 * at the API Gateway). There is no per-site ownership: the documents give logistics staff the whole cold chain.
 */
@RestController
@RequestMapping("/api/v1/fridges")
@Tag(name = "Fridges")
class FridgeController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    /** 8 to 64 characters of letters, digits and {@code . _ : -} (a UUID fits); the column allows the same. */
    private static final Pattern KEY_FORMAT = Pattern.compile("[A-Za-z0-9._:-]{8,64}");
    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    private static final String BASE = "/api/v1/fridges/";
    /** The label goes into alerts and events (LOPDP): a place or a fridge name, never a person. */
    static final String LABEL_DESCRIPTION = "What people call it (a place or a fridge name, never a person); it travels "
            + "in alerts and events, so it holds no personal data";

    private final RegisterFridgeUseCase register;
    private final ListFridgesUseCase list;
    private final FridgeReadingsUseCase readings;

    FridgeController(RegisterFridgeUseCase register, ListFridgesUseCase list, FridgeReadingsUseCase readings) {
        this.register = register;
        this.list = list;
        this.readings = readings;
    }

    @Schema(name = "FridgeRequest", description = "A fridge to register. Without `tempMin` and `tempMax` it takes the "
            + "default range of its component; give both to adjust it.")
    record FridgeRequest(
            @Schema(description = "What people call it; it travels in alerts, so no personal data", example = "Plasma 2, blood bank",
                    maxLength = 80) @NotBlank @Size(max = Fridge.MAX_LABEL) String label,
            @Schema(description = "Donation point or hospital that holds it (an id of another service)") @NotNull UUID locationId,
            @Schema(description = "What it keeps") @NotNull Component component,
            @Schema(description = "Lowest acceptable temperature, degrees Celsius", example = "-40") Double tempMin,
            @Schema(description = "Highest acceptable temperature, degrees Celsius", example = "-18") Double tempMax) {
    }

    @Schema(name = "FridgeResponse", description = "A registered fridge; its id is also the id of its sensor")
    record FridgeResponse(UUID id, @Schema(description = LABEL_DESCRIPTION) String label, UUID locationId, Component component, double tempMin, double tempMax,
            @Schema(description = "When it was registered (UTC)") Instant createdAt) {

        static FridgeResponse of(Fridge f, Instant createdAt) {
            return new FridgeResponse(f.id(), f.label(), f.locationId(), f.component(), f.range().min(),
                    f.range().max(), createdAt);
        }
    }

    @Schema(name = "LastReading", description = "The most recent reading of a fridge")
    record LastReadingResponse(@Schema(description = "When the sensor measured (UTC)") Instant measuredAt,
            @Schema(description = "Degrees Celsius") double temperature) {
    }

    @Schema(name = "FridgeListItem", description = "A fridge with its latest reading")
    record FridgeListItem(UUID id, @Schema(description = LABEL_DESCRIPTION) String label, UUID locationId, Component component, double tempMin, double tempMax,
            Instant createdAt,
            @Schema(description = "Absent until the first reading arrives", nullable = true) LastReadingResponse lastReading) {

        static FridgeListItem of(FridgeSummary s) {
            Fridge f = s.fridge();
            LastReadingResponse last = s.lastReading() == null ? null
                    : new LastReadingResponse(s.lastReading().measuredAt(), s.lastReading().temperature());
            return new FridgeListItem(f.id(), f.label(), f.locationId(), f.component(), f.range().min(),
                    f.range().max(), s.createdAt(), last);
        }
    }

    @Schema(name = "FridgePage", description = "One page of fridges")
    record FridgePageResponse(List<FridgeListItem> items, @Schema(description = "Page number, from 0") int page,
            @Schema(description = "Items per page") int size, @Schema(description = "All fridges") long total) {

        static FridgePageResponse of(FridgePage p) {
            return new FridgePageResponse(p.items().stream().map(FridgeListItem::of).toList(), p.page(), p.size(),
                    p.total());
        }
    }

    @PostMapping
    @Operation(operationId = "registerFridge", summary = "Register a fridge and link its sensor (role logistics)",
            description = "The sensor is the fridge: publish its readings to `yawar/coldchain/{id}/temp`. Without a range "
                    + "the fridge takes the default of its component. `Idempotency-Key` is required: a repeat with the "
                    + "same key and the same fridge returns the stored one (201 again, same body and `Location`); the "
                    + "same key with another fridge answers 422 `idempotency-key-reused`. A location cannot have two "
                    + "fridges with the same label (409 `duplicate-fridge`).")
    @ApiResponse(responseCode = "201", description = "Registered (or the stored result of a repeated request)",
            headers = @Header(name = HttpHeaders.LOCATION, description = "URL of the fridge", schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = FridgeResponse.class)))
    @ApiResponse(responseCode = "400", description = "`idempotency-key-required` (header missing or blank), "
            + "`idempotency-key-invalid` (not 8 to 64 characters of letters, digits and `. _ : -`) or `invalid-request` "
            + "(the body is missing a field or has a wrong one)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the logistics role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "409", description = "`duplicate-fridge`: the location already has a fridge with that label",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`invalid-fridge` (a business rule failed, see `reason`) or "
            + "`idempotency-key-reused`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<FridgeResponse> registerFridge(
            @Parameter(description = "Client-chosen key (8 to 64 characters of letters, digits and `. _ : -`; a UUID "
                    + "is fine), the same for every retry of one registration", required = true,
                    schema = @Schema(type = "string", minLength = 8, maxLength = 64, pattern = "^[A-Za-z0-9._:-]{8,64}$"))
            @RequestHeader(value = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody FridgeRequest request) {
        requireValidKey(idempotencyKey);
        Registration registration = register.register(request.label(), request.locationId(), request.component(),
                request.tempMin(), request.tempMax(), idempotencyKey);
        return ResponseEntity.created(URI.create(BASE + registration.fridge().id()))
                .body(FridgeResponse.of(registration.fridge(), registration.createdAt()));
    }

    @GetMapping
    @Operation(operationId = "listFridges", summary = "The fridges with their latest reading (role logistics)",
            description = "By label, at most 50 per page. The status and the open excursion of the dashboard arrive "
                    + "with YAW-244.")
    @ApiResponse(responseCode = "200", description = "One page of fridges",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = FridgePageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: page or size out of range",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the logistics role; empty body",
            content = @Content)
    FridgePageResponse listFridges(
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @Parameter(description = "Fridges per page, 1 to 50") @RequestParam(defaultValue = "20") @Min(1) @Max(ListFridgesUseCase.MAX_PAGE_SIZE) int size) {
        return FridgePageResponse.of(list.list(page, size));
    }

    @Schema(name = "ReadingPoint", description = "One raw reading")
    record ReadingPointResponse(@Schema(description = "When the sensor measured (UTC)") Instant measuredAt,
            @Schema(description = "Degrees Celsius") double temperature) {
    }

    @Schema(name = "BucketPoint", description = "Minimum, maximum and average of one 5-minute bucket")
    record BucketPointResponse(@Schema(description = "Start of the bucket (UTC)") Instant bucket,
            @Schema(description = "Lowest reading of the bucket, degrees Celsius") double min,
            @Schema(description = "Highest reading of the bucket, degrees Celsius") double max,
            @Schema(description = "Average of the bucket, degrees Celsius") double avg) {
    }

    @Schema(name = "ReadingsPage", description = "One page of the readings of a fridge: `readings` when the resolution "
            + "is `raw`, `buckets` when it is `5min` (the other member is absent)")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ReadingsPageResponse(UUID fridgeId, @Schema(description = "`raw` or `5min`") String resolution,
            @Schema(description = "Start of the period, inclusive (UTC)") Instant from,
            @Schema(description = "End of the period, exclusive (UTC)") Instant to,
            List<ReadingPointResponse> readings, List<BucketPointResponse> buckets,
            @Schema(description = "Page number, from 0") int page, @Schema(description = "Items per page") int size,
            @Schema(description = "All items of the period") long total) {
    }

    @GetMapping("/{id}/readings")
    @Operation(operationId = "listFridgeReadings", summary = "Readings of a fridge over a period (role logistics)",
            description = "Oldest first, at most 50 per page. `resolution=raw` (default) returns the readings as "
                    + "measured for a period of at most 24 hours; `resolution=5min` returns minimum, maximum and "
                    + "average per 5-minute bucket from the continuous aggregate for a period of at most 31 days. The "
                    + "aggregate is refreshed every 5 minutes over the last hour and leaves the open bucket out, so "
                    + "it lags by up to about 10 minutes and does not include readings that arrive more than an hour "
                    + "late; raw readings are always complete. Without `to` the period ends now, without `from` it is "
                    + "the hour before `to`.")
    @ApiResponse(responseCode = "200", description = "One page of readings",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ReadingsPageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID, a parameter is "
            + "malformed or out of range, `from` is not before `to`, or the period is longer than the resolution allows",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the logistics role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`fridge-not-found`: no such fridge",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ReadingsPageResponse listFridgeReadings(@PathVariable UUID id,
            @Parameter(description = "Start of the period, inclusive (ISO-8601 instant); default: one hour before `to`")
            @RequestParam(required = false) Instant from,
            @Parameter(description = "End of the period, exclusive (ISO-8601 instant); default: now")
            @RequestParam(required = false) Instant to,
            @Parameter(description = "`raw` (default) or `5min`", schema = @Schema(allowableValues = {"raw", "5min"}))
            @RequestParam(defaultValue = "raw") String resolution,
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(100000) int page,
            @Parameter(description = "Items per page, 1 to 50") @RequestParam(defaultValue = "50") @Min(1) @Max(FridgeReadingsUseCase.MAX_PAGE_SIZE) int size) {
        boolean aggregate = switch (resolution) {
            case "raw" -> false;
            case "5min" -> true;
            default -> throw new InvalidReadingsQueryException("resolution");
        };
        Period period = readings.period(from, to);
        if (aggregate) {
            var result = readings.fiveMinute(id, period.from(), period.to(), page, size);
            return new ReadingsPageResponse(id, "5min", period.from(), period.to(), null,
                    result.items().stream().map(b -> new BucketPointResponse(b.bucket(), b.min(), b.max(), b.avg()))
                            .toList(), result.page(), result.size(), result.total());
        }
        var result = readings.raw(id, period.from(), period.to(), page, size);
        return new ReadingsPageResponse(id, "raw", period.from(), period.to(),
                result.items().stream().map(r -> new ReadingPointResponse(r.measuredAt(), r.temperature())).toList(),
                null, result.page(), result.size(), result.total());
    }

    static void requireValidKey(String key) {
        if (key == null || key.isBlank()) {
            throw badRequest("idempotency-key-required", "Falta Idempotency-Key",
                    "Envía en Idempotency-Key un valor único por registro (por ejemplo un UUID).");
        }
        if (!KEY_FORMAT.matcher(key).matches()) {
            throw badRequest("idempotency-key-invalid", "Idempotency-Key no válido",
                    "Idempotency-Key debe tener de 8 a 64 caracteres: letras, dígitos y . _ : -");
        }
    }

    private static ErrorResponseException badRequest(String type, String title, String detail) {
        return new ErrorResponseException(HttpStatus.BAD_REQUEST,
                ProblemExceptionHandler.problem(HttpStatus.BAD_REQUEST, type, title, detail), null);
    }
}
