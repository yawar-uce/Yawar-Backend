package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.telegram.TelegramLinks;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Connects and disconnects the Telegram chat of the donor of the token. */
@RestController
@RequestMapping("/api/v1/notifications")
@Tag(name = "Settings")
@ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
@ApiResponse(responseCode = "403", description = "Not a donor; empty body", content = @Content)
@ApiResponse(responseCode = "409", description = "`donor-not-ready` (with `Retry-After`) or `telegram-not-available`",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
class TelegramController {

    private final TelegramLinks links;

    TelegramController(TelegramLinks links) {
        this.links = links;
    }

    @Schema(name = "TelegramLink")
    record LinkResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, format = "uri") String url,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant expiresAt) {
    }

    @PostMapping("/telegram-links")
    @Operation(operationId = "createTelegramLink", summary = "A one-time link to connect Telegram",
            description = "Role: donor. It works once and for 10 minutes; a new one cancels the one before.")
    @ApiResponse(responseCode = "201", description = "The link", content = @Content(mediaType = "application/json",
            schema = @Schema(implementation = LinkResponse.class)))
    @ApiResponse(responseCode = "429", description = "`telegram-link-limit`, with `Retry-After`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    ResponseEntity<LinkResponse> create(@Parameter(hidden = true) Authentication user) {
        TelegramLinks.Link link = links.create(user.getName());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(new LinkResponse(link.url(), link.expiresAt()));
    }

    @DeleteMapping("/telegram-link")
    @Operation(operationId = "deleteTelegramLink", summary = "Disconnect Telegram", description = "Role: donor.")
    @ApiResponse(responseCode = "204", description = "No chat is linked", content = @Content)
    ResponseEntity<Void> delete(@Parameter(hidden = true) Authentication user) {
        links.remove(user.getName());
        return ResponseEntity.noContent().build();
    }
}
