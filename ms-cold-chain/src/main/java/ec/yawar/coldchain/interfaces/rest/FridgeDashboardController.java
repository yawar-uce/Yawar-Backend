package ec.yawar.coldchain.interfaces.rest;

import ec.yawar.coldchain.application.FridgeDashboard.ExcursionItem;
import ec.yawar.coldchain.application.FridgeDashboard.ExcursionPage;
import ec.yawar.coldchain.application.FridgeDashboard.FridgePage;
import ec.yawar.coldchain.application.FridgeDashboard.FridgeSummary;
import ec.yawar.coldchain.application.FridgeDashboard.Overview;
import ec.yawar.coldchain.application.FridgeDashboardUseCase;
import ec.yawar.coldchain.domain.Component;
import ec.yawar.coldchain.domain.ExcursionStatus;
import ec.yawar.coldchain.domain.Fridge;
import ec.yawar.coldchain.domain.FridgeStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The cold-chain dashboard (YAW-244, HU-14 "the alert on the dashboard"): every fridge with its status, last reading and
 * open excursion, one fridge, and the counts of the fleet. The status is derived by the database. SecurityConfig lets
 * only the role logistics in (a donor gets 403 here and at the API Gateway); there is no per-site ownership, the
 * documents give logistics staff the whole cold chain.
 */
@RestController
@RequestMapping("/api/v1/fridges")
@Tag(name = "Dashboard")
class FridgeDashboardController {

    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    static final String LABEL_DESCRIPTION = FridgeController.LABEL_DESCRIPTION;

    private final FridgeDashboardUseCase dashboard;

    FridgeDashboardController(FridgeDashboardUseCase dashboard) {
        this.dashboard = dashboard;
    }

    @Schema(name = "LastReading", description = "The most recent reading of a fridge",
            requiredProperties = {"measuredAt", "temperature"})
    record LastReadingResponse(@Schema(description = "When the sensor measured (UTC)") Instant measuredAt,
            @Schema(description = "Degrees Celsius") double temperature) {
    }

    @Schema(name = "OpenExcursion", description = "The excursion that is open: the fridge is out of its range",
            requiredProperties = {"id", "startedAt", "exceededAllowedTime", "exceededAt", "durationSeconds"})
    record OpenExcursionResponse(UUID id,
            @Schema(description = "First out-of-range reading of the run (sensor time, UTC)") Instant startedAt,
            @Schema(description = "True once it has lasted the allowed time and the units are quarantined (RF-30)")
            boolean exceededAllowedTime,
            @Schema(description = "When it exceeded the allowed time; null while it has not") Instant exceededAt,
            @Schema(description = "How long it has lasted when the response was built") long durationSeconds) {
    }

    @Schema(name = "FridgeDashboardItem", description = "A fridge as the dashboard shows it: range, status, last "
            + "reading and open excursion",
            requiredProperties = {"id", "label", "locationId", "component", "tempMin", "tempMax", "demo",
                    "createdAt", "status", "silent", "lastReading", "openExcursion"})
    record FridgeDashboardItem(UUID id, @Schema(description = LABEL_DESCRIPTION) String label, UUID locationId,
            Component component, double tempMin, double tempMax,
            @Schema(description = FridgeController.DEMO_DESCRIPTION) boolean demo,
            @Schema(description = "When it was registered (UTC)") Instant createdAt,
            @Schema(description = "`EXCURSION`: an excursion is open, or the last reading is fresh and outside the "
                    + "range. `NO_DATA`: no excursion is open and there is no reading or the last one is older than "
                    + "the staleness limit. `IN_RANGE`: a fresh last reading inside the range (the limits are in "
                    + "range). An open excursion wins over silence.") FridgeStatus status,
            @Schema(description = "True when there is no reading or the last one is older than the staleness limit "
                    + "(the sensor is silent, RF-31), also when the status is `EXCURSION` because the excursion stays "
                    + "open while the sensor is silent") boolean silent,
            @Schema(description = "Null until the first reading arrives") LastReadingResponse lastReading,
            @Schema(description = "Null when no excursion is open") OpenExcursionResponse openExcursion) {

        static FridgeDashboardItem of(FridgeSummary s) {
            Fridge f = s.fridge();
            LastReadingResponse last = s.lastReading() == null ? null
                    : new LastReadingResponse(s.lastReading().measuredAt(), s.lastReading().temperature());
            OpenExcursionResponse open = s.openExcursion() == null ? null
                    : new OpenExcursionResponse(s.openExcursion().id(), s.openExcursion().startedAt(),
                            s.openExcursion().exceededAllowedTime(), s.openExcursion().exceededAt(),
                            s.openExcursion().durationSeconds());
            return new FridgeDashboardItem(f.id(), f.label(), f.locationId(), f.component(), f.range().min(),
                    f.range().max(), f.demo(), s.createdAt(), s.status(), s.silent(), last, open);
        }
    }

    @Schema(name = "FridgePage", description = "One page of fridges",
            requiredProperties = {"items", "page", "size", "total"})
    record FridgePageResponse(List<FridgeDashboardItem> items, @Schema(description = "Page number, from 0") int page,
            @Schema(description = "Items per page") int size,
            @Schema(description = "All fridges that match the filter") long total) {

        static FridgePageResponse of(FridgePage p) {
            return new FridgePageResponse(p.items().stream().map(FridgeDashboardItem::of).toList(), p.page(), p.size(),
                    p.total());
        }
    }

    @Schema(name = "StatusCounts", description = "Fridges per status",
            requiredProperties = {"inRange", "excursion", "noData"})
    record StatusCountsResponse(long inRange, long excursion, long noData) {
    }

    @Schema(name = "FridgeOverview", description = "The counts of the whole fleet at one instant, taken by one "
            + "statement so that they add up",
            requiredProperties = {"generatedAt", "fridges", "byStatus", "silent", "openExcursions",
                    "openExceededAllowedTime", "startedLast24h"})
    record FridgeOverviewResponse(@Schema(description = "When the counts were taken (UTC)") Instant generatedAt,
            @Schema(description = "Registered fridges") long fridges, StatusCountsResponse byStatus,
            @Schema(description = "Fridges whose sensor is silent (no reading or an old one)") long silent,
            @Schema(description = "Open excursions (at most one per fridge)") long openExcursions,
            @Schema(description = "Open excursions that exceeded the allowed time (units quarantined)")
            long openExceededAllowedTime,
            @Schema(description = "Excursions, open or closed, that started in the 24 hours before `generatedAt`")
            long startedLast24h) {

        static FridgeOverviewResponse of(Overview o) {
            return new FridgeOverviewResponse(o.generatedAt(), o.fridges(),
                    new StatusCountsResponse(o.inRange(), o.excursion(), o.noData()), o.silent(), o.openExcursions(),
                    o.openExceededAllowedTime(), o.startedLast24h());
        }
    }

    @Schema(name = "ExcursionItem", description = "One excursion of a fridge",
            requiredProperties = {"id", "status", "startedAt", "endedAt", "exceededAllowedTime", "exceededAt",
                    "durationSeconds", "demo"})
    record ExcursionItemResponse(UUID id, ExcursionStatus status,
            @Schema(description = "First out-of-range reading of the run (sensor time, UTC)") Instant startedAt,
            @Schema(description = "First reading back in range after it; null while it is open") Instant endedAt,
            @Schema(description = "True once it lasted the allowed time and the units were quarantined (RF-30)")
            boolean exceededAllowedTime,
            @Schema(description = "When it exceeded the allowed time; null while it has not") Instant exceededAt,
            @Schema(description = "From the start to the end, or to the time of the response while it is open")
            long durationSeconds,
            @Schema(description = "True when the fridge is of a demonstration: its sensor is the simulator, so this "
                    + "excursion is not a real one") boolean demo) {

        static ExcursionItemResponse of(ExcursionItem e) {
            return new ExcursionItemResponse(e.id(), e.status(), e.startedAt(), e.endedAt(), e.exceededAllowedTime(),
                    e.exceededAt(), e.durationSeconds(), e.demo());
        }
    }

    @Schema(name = "ExcursionPage", description = "One page of the excursions of a fridge, newest first",
            requiredProperties = {"fridgeId", "from", "to", "items", "page", "size", "total"})
    record ExcursionPageResponse(UUID fridgeId,
            @Schema(description = "Start of the period, inclusive (UTC)") Instant from,
            @Schema(description = "End of the period, exclusive (UTC)") Instant to,
            List<ExcursionItemResponse> items, @Schema(description = "Page number, from 0") int page,
            @Schema(description = "Items per page") int size,
            @Schema(description = "All excursions of the period that match the filter") long total) {

        static ExcursionPageResponse of(UUID fridgeId, FridgeDashboardUseCase.Period period, ExcursionPage p) {
            return new ExcursionPageResponse(fridgeId, period.from(), period.to(),
                    p.items().stream().map(ExcursionItemResponse::of).toList(), p.page(), p.size(), p.total());
        }
    }

    @GetMapping
    @Operation(operationId = "listFridges", summary = "The fridges with status, last reading and open excursion "
            + "(role logistics)",
            description = "By label, at most 50 per page. `status` keeps only the fridges in that status (for example "
                    + "`EXCURSION` for the fridges that need attention). The status is derived by the database from the "
                    + "last reading and the open excursion; a sensor that reported nothing for longer than the "
                    + "staleness limit (default one minute) is silent.")
    @ApiResponse(responseCode = "200", description = "One page of fridges",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = FridgePageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: page or size out of range, or an unknown status",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the logistics role; empty body",
            content = @Content)
    FridgePageResponse listFridges(
            @Parameter(description = "Only the fridges in this status") @RequestParam(required = false) FridgeStatus status,
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @Parameter(description = "Fridges per page, 1 to 50") @RequestParam(defaultValue = "20") @Min(1) @Max(FridgeDashboardUseCase.MAX_PAGE_SIZE) int size) {
        return FridgePageResponse.of(dashboard.list(status, page, size));
    }

    @GetMapping("/summary")
    @Operation(operationId = "getFridgeOverview", summary = "The counts of the fleet by status and the open excursions "
            + "(role logistics)",
            description = "Fridges per status, silent sensors, open excursions (and how many exceeded the allowed time) "
                    + "and the excursions that started in the last 24 hours, all from one statement. Not paginated: "
                    + "the answer has a fixed size.")
    @ApiResponse(responseCode = "200", description = "The counts",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = FridgeOverviewResponse.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the logistics role; empty body",
            content = @Content)
    FridgeOverviewResponse getFridgeOverview() {
        return FridgeOverviewResponse.of(dashboard.overview());
    }

    @GetMapping("/{id}")
    @Operation(operationId = "getFridge", summary = "One fridge with status, last reading and open excursion "
            + "(role logistics)")
    @ApiResponse(responseCode = "200", description = "The fridge",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = FridgeDashboardItem.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the logistics role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`fridge-not-found`: no such fridge",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    FridgeDashboardItem getFridge(@PathVariable UUID id) {
        return FridgeDashboardItem.of(dashboard.detail(id));
    }

    @GetMapping("/{id}/excursions")
    @Operation(operationId = "listFridgeExcursions", summary = "The excursions of a fridge over a period (role logistics)",
            description = "Newest first, at most 50 per page. Those that started in `[from, to)`, optionally only `OPEN` "
                    + "or `CLOSED`. Without `to` the period ends now, without `from` it starts 30 days before `to`; it "
                    + "is at most 366 days. An excursion that started before `from` and is still open is not in the "
                    + "period: use the open excursion of the fridge for that.")
    @ApiResponse(responseCode = "200", description = "One page of excursions",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ExcursionPageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID, a parameter is malformed "
            + "or out of range, `status` is unknown, `from` is not before `to`, or the period is longer than 366 days",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the logistics role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`fridge-not-found`: no such fridge",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ExcursionPageResponse listFridgeExcursions(@PathVariable UUID id,
            @Parameter(description = "Start of the period, inclusive (ISO-8601 instant); default: 30 days before `to`")
            @RequestParam(required = false) Instant from,
            @Parameter(description = "End of the period, exclusive (ISO-8601 instant); default: now")
            @RequestParam(required = false) Instant to,
            @Parameter(description = "Only the excursions in this state") @RequestParam(required = false) ExcursionStatus status,
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @Parameter(description = "Excursions per page, 1 to 50") @RequestParam(defaultValue = "20") @Min(1) @Max(FridgeDashboardUseCase.MAX_PAGE_SIZE) int size) {
        FridgeDashboardUseCase.Period period = dashboard.period(from, to);
        return ExcursionPageResponse.of(id, period,
                dashboard.excursions(id, status, period.from(), period.to(), page, size));
    }
}
