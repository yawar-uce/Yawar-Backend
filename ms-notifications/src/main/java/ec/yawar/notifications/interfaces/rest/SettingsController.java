package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.contact.ContactSettings;
import ec.yawar.notifications.application.contact.Settings;
import ec.yawar.notifications.domain.contact.Channel;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The channel of the donor of the token. */
@RestController
@RequestMapping("/api/v1/notifications")
@Tag(name = "Settings")
@ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body", content = @Content)
@ApiResponse(responseCode = "403", description = "Not a donor; empty body", content = @Content)
@ApiResponse(responseCode = "409", description = "`donor-not-ready` (with `Retry-After`) or `telegram-not-linked`",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
class SettingsController {

    private final ContactSettings settings;

    SettingsController(ContactSettings settings) {
        this.settings = settings;
    }

    @Schema(name = "UpdateSettings")
    record Update(@NotNull @Schema(requiredMode = RequiredMode.REQUIRED) Channel channel,
            @Schema(description = "Receive the invitations of campaigns. Left out: it does not change")
            Boolean campaignInvitations) {
    }

    @GetMapping("/settings")
    @Operation(operationId = "getSettings", summary = "The channel of the donor and everything stored about them",
            description = "Role: donor.")
    @ApiResponse(responseCode = "200", description = "The settings, with their `ETag`", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = SettingsResponse.class)))
    ResponseEntity<SettingsResponse> get(@Parameter(hidden = true) Authentication user) {
        return answer(settings.of(user.getName()));
    }

    @PutMapping("/settings")
    @Operation(operationId = "updateSettings", summary = "Choose the channel and the invitations of campaigns",
            description = "Role: donor.")
    @ApiResponse(responseCode = "200", description = "The new settings, with their `ETag`", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = SettingsResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "412", description = "`stale-settings`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "428", description = "`if-match-required`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    ResponseEntity<SettingsResponse> put(@Parameter(hidden = true) Authentication user,
            @Parameter(required = true) @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody Update update) {
        return answer(settings.choose(user.getName(), ETags.required(ifMatch), update.channel(),
                update.campaignInvitations()));
    }

    private static ResponseEntity<SettingsResponse> answer(Settings settings) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .eTag(ETags.of(settings.contact().version())).body(SettingsResponse.from(settings));
    }
}
