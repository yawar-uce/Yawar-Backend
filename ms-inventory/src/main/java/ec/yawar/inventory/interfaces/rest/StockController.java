package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.application.InventoryQueryService;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Aggregated stock (HU-19, HU-21) and the summary of the inventory dashboard. Roles: SecurityConfig. */
@RestController
@RequestMapping("/api/v1/stock")
@Tag(name = "Stock")
class StockController {

    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

    private final InventoryQueryService queries;

    StockController(InventoryQueryService queries) {
        this.queries = queries;
    }

    @GetMapping
    @Operation(operationId = "getStock", summary = "Available stock by bank, blood type and component",
            description = "Roles: hospital, logistics, administrator, auditor, agent. Counts of AVAILABLE units "
                    + "that have not expired, grouped by bank, blood type and component. Every filter is optional. "
                    + "It never returns units: this is the only inventory operation a hospital may call. "
                    + "`critical` tells whether a line is below the minimum stock of its bank and blood type; a "
                    + "combination that ran out is listed with `available` 0 while its minimum is above 0.")
    @ApiResponse(responseCode = "200", description = "The stock",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = StockResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: a filter is malformed",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has none of the roles; empty body",
            content = @Content)
    StockResponse stock(
            @Parameter(description = "Only this bank") @RequestParam(required = false) UUID bankId,
            @Parameter(description = "Only this blood type") @RequestParam(required = false) BloodType bloodType,
            @Parameter(description = "Only this component") @RequestParam(required = false) Component component) {
        return StockResponse.from(queries.stock(bankId, bloodType, component), queries.now());
    }

    @GetMapping("/summary")
    @Operation(operationId = "getStockSummary", summary = "Inventory summary for the dashboard",
            description = "Roles: logistics, administrator, auditor. Available units per blood type, units in "
                    + "quarantine, reserved and in transit, units about to expire and the stocks that are below "
                    + "their minimum.")
    @ApiResponse(responseCode = "200", description = "The summary",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = StockSummaryResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: bankId is not a UUID",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has none of the roles; empty body",
            content = @Content)
    StockSummaryResponse summary(
            @Parameter(description = "Only this bank") @RequestParam(required = false) UUID bankId) {
        return StockSummaryResponse.from(queries.summary(bankId), queries.now(), queries.expiringDays());
    }
}
