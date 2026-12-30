package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.contact.InvitationStop;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stops the invitations of campaigns for who holds the code of the link of an email. Nobody signs in: the code is the
 * proof. There is no GET on purpose, because mail filters open the links they see: only this POST, which the page of the
 * web app sends when the person confirms, changes anything.
 */
@RestController
@RequestMapping("/api/v1/notifications/campaigns")
@Tag(name = "Settings")
class UnsubscribeController {

    private final InvitationStop stop;

    UnsubscribeController(InvitationStop stop) {
        this.stop = stop;
    }

    /** The limit of the length only keeps a huge text from being hashed. */
    @Schema(name = "Unsubscribe")
    record Request(@NotBlank @Size(max = 200)
            @Schema(requiredMode = RequiredMode.REQUIRED, minLength = 1, maxLength = 200) String code) {
    }

    @PostMapping("/unsubscribe")
    @SecurityRequirements
    @Operation(operationId = "unsubscribeFromCampaigns", summary = "Stop the invitations of campaigns with the code "
            + "of an email", description = "Public: no token. Limited by address.")
    @ApiResponse(responseCode = "204", description = "Always, whether the code is valid, used, expired or made up",
            content = @Content)
    @ApiResponse(responseCode = "400", description = "`invalid-request`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "429", description = "`unsubscribe-limit`, with `Retry-After`", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = Problem.class)))
    ResponseEntity<Void> unsubscribe(@Valid @RequestBody Request request, HttpServletRequest http) {
        stop.stop(request.code(), http.getRemoteAddr());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
