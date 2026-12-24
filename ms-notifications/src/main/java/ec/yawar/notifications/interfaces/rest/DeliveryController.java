package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.delivery.DeliveryLog;
import ec.yawar.notifications.application.delivery.DeliveryLog.Filter;
import ec.yawar.notifications.application.delivery.DeliveryStatus;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.message.Texts;
import ec.yawar.notifications.interfaces.rest.DeliveryPageResponse.DeliveryChannel;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** How the messages that left the app ended. */
@RestController
@RequestMapping("/api/v1/notifications/deliveries")
@Tag(name = "Deliveries")
@ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
@ApiResponse(responseCode = "403", description = "Neither administrator nor auditor; empty body", content = @Content)
class DeliveryController {

    private final DeliveryLog log;

    DeliveryController(DeliveryLog log) {
        this.log = log;
    }

    @GetMapping
    @Operation(operationId = "listDeliveries", summary = "Delivery log", description = "Roles: administrator, "
            + "auditor. Never an address, a chat id or the text. The dates are local (America/Guayaquil), included.")
    @ApiResponse(responseCode = "200", description = "One page of deliveries", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = DeliveryPageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    ResponseEntity<DeliveryPageResponse> list(@RequestParam(required = false) DeliveryStatus status,
            @RequestParam(required = false) DeliveryChannel channel, @RequestParam(required = false) UUID donorId,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        if (from != null && to != null && to.isBefore(from)) {
            throw ProblemExceptionHandler.invertedDates();
        }
        Filter filter = new Filter(status, channel == null ? null : Channel.valueOf(channel.name()), donorId,
                startOf(from), startOf(to == null ? null : to.plusDays(1)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(DeliveryPageResponse.from(log.page(filter, page, size)));
    }

    private static Instant startOf(LocalDate day) {
        return day == null ? null : day.atStartOfDay(Texts.ECUADOR).toInstant();
    }
}
