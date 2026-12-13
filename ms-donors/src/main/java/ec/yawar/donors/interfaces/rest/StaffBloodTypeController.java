package ec.yawar.donors.interfaces.rest;

import ec.yawar.donors.application.BloodTypeCorrectionUseCase;
import ec.yawar.donors.application.ConfirmBloodTypeUseCase;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/donors")
@Tag(name = "Staff")
class StaffBloodTypeController {

    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

    private final ConfirmBloodTypeUseCase confirm;

    private final BloodTypeCorrectionUseCase corrections;

    StaffBloodTypeController(ConfirmBloodTypeUseCase confirm, BloodTypeCorrectionUseCase corrections) {
        this.confirm = confirm;
        this.corrections = corrections;
    }

    @GetMapping("/blood-type-corrections")
    @Operation(operationId = "listBloodTypeCorrections", summary = "Pending correction requests (recruitment)",
            description = "Only the role `recruitment`. Oldest first, at most 100; donor ids and dates only. "
                    + "Confirming the donor's blood type closes the request.")
    @ApiResponse(responseCode = "200", description = "The open requests",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    array = @ArraySchema(schema = @Schema(implementation = PendingCorrection.class))))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has no recruitment role; empty body", content = @Content)
    List<PendingCorrection> pending() {
        return corrections.pending().stream()
                .map(p -> new PendingCorrection(p.donor().value(), p.requestedAt())).toList();
    }

    @PutMapping("/{donorId}/blood-type")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "confirmDonorBloodType", summary = "Confirm or correct a donor's blood type (recruitment)",
            description = "Only the role `recruitment`. From then on the donor cannot change it (RF-10, RN-10). Audited.")
    @ApiResponse(responseCode = "204", description = "Confirmed")
    @ApiResponse(responseCode = "400", description = "Not a blood type or not a donor id",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has no recruitment role; empty body", content = @Content)
    @ApiResponse(responseCode = "404", description = "No donor with that id",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "The profile changed at the same time: nothing saved, repeat the request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    void confirm(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt, @PathVariable UUID donorId,
                 @Valid @RequestBody ConfirmBloodTypeRequest request) {
        confirm.execute(new DonorId(donorId), BloodType.fromLabel(request.bloodType()),
                UserId.fromSubject(jwt.getSubject()));
    }

    @Schema(requiredProperties = {"donorId", "requestedAt"})
    record PendingCorrection(UUID donorId, Instant requestedAt) {
    }

    record ConfirmBloodTypeRequest(
            @Schema(description = "Blood type determined by staff", example = "O+")
            @NotNull @Pattern(regexp = "(O|A|B|AB)[+-]") String bloodType) {

        /** Health data stays out of logs. */
        @Override
        public String toString() {
            return "ConfirmBloodTypeRequest[…]";
        }
    }
}
