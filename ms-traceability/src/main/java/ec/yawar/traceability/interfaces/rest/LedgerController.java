package ec.yawar.traceability.interfaces.rest;

import ec.yawar.traceability.application.query.CheckIntegrity;
import ec.yawar.traceability.application.query.LedgerQueries;
import ec.yawar.traceability.application.query.Page;
import ec.yawar.traceability.domain.ledger.LedgerEntry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The ledger for the auditor and the administrator: the events, a file of them and the check of the hash chain. */
@RestController
@RequestMapping("/api/v1/traceability")
@Tag(name = "Ledger")
@ApiResponse(responseCode = "400", description = "`invalid-request`; `code` says when the dates are the reason",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
@ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
@ApiResponse(responseCode = "403", description = "Without the role; empty body", content = @Content)
class LedgerController {

    private static final ZoneId ECUADOR = ZoneId.of("America/Guayaquil");
    private static final int MAX_DAYS = 31;

    private final LedgerQueries ledger;
    private final CheckIntegrity integrity;
    private final Clock clock;
    private final int exportBatch;

    LedgerController(LedgerQueries ledger, CheckIntegrity integrity, Clock clock,
            @Value("${yawar.traceability.export.batch-size:500}") int exportBatch) {
        this.ledger = ledger;
        this.integrity = integrity;
        this.clock = clock;
        this.exportBatch = exportBatch;
    }

    @GetMapping("/events")
    @Operation(operationId = "listEvents", summary = "Events of the ledger, filtered and paged",
            description = "Roles: auditor, administrator. The last one recorded first.")
    @ApiResponse(responseCode = "200", description = "One page of events", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = EventPageResponse.class)))
    EventPageResponse list(@RequestParam(required = false) @Size(max = 120) String eventType,
            @RequestParam(required = false) @Size(max = 200) String aggregateId,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(Page.MAX_SIZE) int size) {
        return EventPageResponse.from(ledger.list(filter(eventType, aggregateId, from, to), page, size));
    }

    /** Written as it is read, in batches: a month of events never sits in memory. */
    @GetMapping("/events/export")
    @Operation(operationId = "exportEvents", summary = "Events of a range of dates as a CSV file",
            description = "Roles: auditor, administrator. `from` and `to` span 31 days at most.")
    @ApiResponse(responseCode = "200", description = "The file, sent as an attachment",
            content = @Content(mediaType = "text/csv", schema = @Schema(type = "string")))
    void export(@RequestParam(required = false) @Size(max = 120) String eventType,
            @RequestParam(required = false) @Size(max = 200) String aggregateId,
            @Parameter(required = true) @RequestParam(required = false) LocalDate from,
            @Parameter(required = true) @RequestParam(required = false) LocalDate to,
            @Parameter(hidden = true) HttpServletResponse response) throws IOException {
        if (from == null || to == null) {
            throw ProblemExceptionHandler.invalidDates("date-range-required", "Indica las fechas desde y hasta.");
        }
        LedgerQueries.Filter filter = filter(eventType, aggregateId, from, to);
        if (!to.isBefore(from.plusDays(MAX_DAYS))) {
            throw ProblemExceptionHandler.invalidDates("date-range-too-long",
                    "El rango de fechas no puede superar 31 días.");
        }
        List<LedgerEntry> rows = ledger.next(filter, null, exportBatch);
        response.setContentType("text/csv");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"yawar-events-" + from + "-" + to + ".csv\"");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        Writer file = response.getWriter();
        file.write(EventCsv.HEADER);
        while (!rows.isEmpty()) {
            for (LedgerEntry row : rows) {
                file.write(EventCsv.line(row));
            }
            rows = ledger.next(filter, rows.getLast(), exportBatch);
        }
    }

    @GetMapping("/integrity")
    @Operation(operationId = "verifyIntegrity", summary = "Check the hash chain of the ledger",
            description = "Roles: auditor, administrator. While `finished` is false, call again from `nextPosition`.")
    @ApiResponse(responseCode = "200", description = "The result, valid or not", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = IntegrityResponse.class)))
    IntegrityResponse verify(@RequestParam(defaultValue = "1") @Min(1) long fromPosition) {
        return IntegrityResponse.from(integrity.from(fromPosition), clock.instant());
    }

    private static LedgerQueries.Filter filter(String eventType, String aggregateId, LocalDate from, LocalDate to) {
        if (from != null && to != null && to.isBefore(from)) {
            throw ProblemExceptionHandler.invalidDates("date-range-inverted",
                    "La fecha final no puede ser anterior a la inicial.");
        }
        return new LedgerQueries.Filter(eventType, aggregateId, startOf(from), to == null ? null : startOf(to.plusDays(1)));
    }

    private static Instant startOf(LocalDate date) {
        return date == null ? null : date.atStartOfDay(ECUADOR).toInstant();
    }
}
