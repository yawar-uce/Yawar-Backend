package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.inbox.Inbox;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The messages of the caller. */
@RestController
@RequestMapping("/api/v1/notifications")
@Tag(name = "Inbox")
@ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
@ApiResponse(responseCode = "403", description = "No role of the inbox (empty body), `hospital-site-missing` or "
        + "`hospital-site-invalid`", content = @Content(mediaType = "application/problem+json",
        schema = @Schema(implementation = Problem.class)))
class InboxController {

    private static final String ROLES = "Roles: donor, recruitment, logistics, hospital, administrator, auditor.";

    private final Inbox inbox;

    InboxController(Inbox inbox) {
        this.inbox = inbox;
    }

    @Schema(name = "UnreadCount")
    record UnreadCount(@Schema(requiredMode = RequiredMode.REQUIRED) long unread) {
    }

    @GetMapping
    @Operation(operationId = "listNotifications", summary = "The inbox of the caller", description = ROLES)
    @ApiResponse(responseCode = "200", description = "One page of messages", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = NotificationPageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    ResponseEntity<NotificationPageResponse> list(@Parameter(hidden = true) JwtAuthenticationToken user,
            @RequestParam(defaultValue = "false") boolean unread,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(NotificationPageResponse.from(inbox.page(Readers.of(user), unread, page, size)));
    }

    @GetMapping("/unread-count")
    @Operation(operationId = "countUnread", summary = "How many messages the caller has not read", description = ROLES)
    @ApiResponse(responseCode = "200", description = "The number for the bell", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = UnreadCount.class)))
    ResponseEntity<UnreadCount> unread(@Parameter(hidden = true) JwtAuthenticationToken user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new UnreadCount(inbox.unread(Readers.of(user))));
    }

    @PostMapping("/{id}/read")
    @Operation(operationId = "markRead", summary = "Mark a message as read", description = ROLES)
    @ApiResponse(responseCode = "204", description = "It is read", content = @Content)
    @ApiResponse(responseCode = "400", description = "`invalid-request`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "404", description = "`notification-not-found`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    ResponseEntity<Void> read(@Parameter(hidden = true) JwtAuthenticationToken user, @PathVariable UUID id) {
        inbox.read(Readers.of(user), id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/read-all")
    @Operation(operationId = "markAllRead", summary = "Mark every message as read", description = ROLES)
    @ApiResponse(responseCode = "204", description = "They are read", content = @Content)
    ResponseEntity<Void> readAll(@Parameter(hidden = true) JwtAuthenticationToken user) {
        inbox.readAll(Readers.of(user));
        return ResponseEntity.noContent().build();
    }
}
