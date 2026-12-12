package ec.yawar.donors.interfaces.rest;

import ec.yawar.donors.application.BloodTypeCorrectionUseCase;
import ec.yawar.donors.application.ChangeConsentUseCase;
import ec.yawar.donors.application.DeleteMyAccountUseCase;
import ec.yawar.donors.application.DonorProfile;
import ec.yawar.donors.application.EligibilityService;
import ec.yawar.donors.application.ExportMyDataUseCase;
import ec.yawar.donors.application.GetOrCreateDonorUseCase;
import ec.yawar.donors.application.TestAccounts;
import ec.yawar.donors.application.UpdateDonorProfileUseCase;
import ec.yawar.donors.domain.RegistrationSource;
import ec.yawar.donors.domain.UserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/donors")
@Tag(name = "Donors")
class DonorController {

    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

    private final GetOrCreateDonorUseCase getOrCreateDonor;

    private final TestAccounts testAccounts;

    private final UpdateDonorProfileUseCase updateDonor;

    private final BloodTypeCorrectionUseCase corrections;

    private final ChangeConsentUseCase changeConsent;

    private final ExportMyDataUseCase exportMyData;

    private final DeleteMyAccountUseCase deleteMyAccount;

    private final EligibilityService eligibility;

    DonorController(GetOrCreateDonorUseCase getOrCreateDonor, TestAccounts testAccounts,
                    UpdateDonorProfileUseCase updateDonor, BloodTypeCorrectionUseCase corrections,
                    ChangeConsentUseCase changeConsent, ExportMyDataUseCase exportMyData,
                    DeleteMyAccountUseCase deleteMyAccount, EligibilityService eligibility) {
        this.getOrCreateDonor = getOrCreateDonor;
        this.testAccounts = testAccounts;
        this.updateDonor = updateDonor;
        this.corrections = corrections;
        this.changeConsent = changeConsent;
        this.exportMyData = exportMyData;
        this.deleteMyAccount = deleteMyAccount;
        this.eligibility = eligibility;
    }

    @GetMapping("/me")
    @Operation(operationId = "getMyDonorProfile",
            summary = "Own donor profile; created on the first call from the privacy consent in the token",
            description = "Returns the caller's donor profile, found by the token's `sub` (never by an id in the path). "
                    + "The first call creates it when the token carries `privacy_consent=accepted`. "
                    + "The active consents are part of this response.")
    @ApiResponse(responseCode = "200", description = "The caller's donor profile",
            headers = @Header(name = HttpHeaders.ETAG, description = "Profile version, e.g. \"0\"; send it back as If-None-Match",
                    schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = DonorResponse.class)))
    @ApiResponse(responseCode = "304", description = "If-None-Match matches the current version; no body",
            headers = @Header(name = HttpHeaders.ETAG, schema = @Schema(type = "string")), content = @Content)
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has no donor role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "409", description = "`concurrent-change`: the data was being changed at the same time; nothing saved, repeat the request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "410", description = "The account was deleted after the sign-in of this token (`auth_time`), or "
            + "the token does not say when that was; no profile is created. Sign in again",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "The token carries no accepted privacy consent; nothing is stored",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    ResponseEntity<DonorResponse> me(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                                     @Parameter(description = "ETag of a previous response; a match answers 304")
                                     @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        DonorProfile profile = getOrCreateDonor.execute(UserId.fromSubject(jwt.getSubject()),
                consentAccepted(jwt.getClaims().get("privacy_consent")), source(jwt.getClaimAsString("idp")),
                testAccounts.includes(jwt.getClaimAsString("email")), jwt.getClaimAsInstant("auth_time"));
        String etag = "\"" + profile.donor().version() + "\"";
        if (matches(ifNoneMatch, etag)) {
            return ResponseEntity.status(304).eTag(etag).build();
        }
        return ResponseEntity.ok().eTag(etag).body(DonorResponse.from(profile, eligibility.nextEligibleDate(profile.donor().id())));
    }

    @PutMapping("/me")
    @Operation(operationId = "updateMyDonorProfile", summary = "Save the caller's complementary profile",
            description = "Replaces the editable profile of the caller (HU-03, HU-04), contact data included. Nothing is mandatory to "
                    + "save; birth date and sex complete the profile. Send the ETag of the last read in `If-Match`.")
    @ApiResponse(responseCode = "200", description = "The saved profile",
            headers = @Header(name = HttpHeaders.ETAG, description = "New version", schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = DonorResponse.class)))
    @ApiResponse(responseCode = "400", description = "A value is not valid; the body names the fields, never the values",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has no donor role; empty body", content = @Content)
    @ApiResponse(responseCode = "404", description = "No profile yet: read it first with GET",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "`concurrent-change`: the data was being changed at the same time; nothing saved, repeat the request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "412", description = "If-Match is not the current version: read the profile again",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Another blood type than the confirmed one: only staff change it",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "428", description = "`if-match-required`: If-Match is missing",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    ResponseEntity<DonorResponse> update(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                                         @Parameter(description = "ETag of the version being edited", required = true)
                                         @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                         @Valid @RequestBody UpdateDonorRequest request) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new IfMatchRequiredException();
        }
        DonorProfile profile = updateDonor.execute(UserId.fromSubject(jwt.getSubject()),
                version -> strongMatch(ifMatch, "\"" + version + "\""), request.toProfile());
        return ResponseEntity.ok().eTag("\"" + profile.donor().version() + "\"").body(DonorResponse.from(profile, eligibility.nextEligibleDate(profile.donor().id())));
    }

    @PostMapping("/me/consents")
    @Operation(operationId = "changeMyConsent", summary = "Grant or revoke one of the caller's consents",
            description = "States the wanted state of a consent (HU-05), so repeating the request changes nothing. "
                    + "`COMMUNICATIONS` is opt-in: off until the donor grants it. `DATA_PROCESSING` cannot be revoked "
                    + "here, because that means deleting the account. A change moves the profile version and "
                    + "publishes `donors.consent.granted` or `donors.consent.revoked`; repeating a request publishes "
                    + "nothing. No If-Match needed.")
    @ApiResponse(responseCode = "200", description = "The profile with its active consents after the request",
            headers = @Header(name = HttpHeaders.ETAG, description = "Current version", schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = DonorResponse.class)))
    @ApiResponse(responseCode = "400", description = "The purpose or the wanted state is missing or not valid",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has no donor role; empty body", content = @Content)
    @ApiResponse(responseCode = "404", description = "No profile yet: read it first with GET",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "`concurrent-change`: the data was being changed at the same time; nothing saved, repeat the request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "`DATA_PROCESSING` cannot be revoked; nothing changes",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    ResponseEntity<DonorResponse> consent(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                                          @Valid @RequestBody ChangeConsentRequest request) {
        DonorProfile profile = changeConsent.execute(UserId.fromSubject(jwt.getSubject()), request.purpose(),
                request.granted());
        return ResponseEntity.ok().eTag("\"" + profile.donor().version() + "\"").body(DonorResponse.from(profile, eligibility.nextEligibleDate(profile.donor().id())));
    }

    @PostMapping("/me/blood-type-correction")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(operationId = "requestBloodTypeCorrection", summary = "Ask staff to review the confirmed blood type",
            description = "For a blood type already confirmed, which the donor cannot edit (HU-04). No body. "
                    + "Asking again while the request is open changes nothing.")
    @ApiResponse(responseCode = "202", description = "Staff will review it")
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has no donor role; empty body", content = @Content)
    @ApiResponse(responseCode = "404", description = "No profile yet: read it first with GET",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "`concurrent-change`: the data was being changed at the same time; nothing saved, repeat the request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "The blood type is not confirmed: the donor can edit it",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    void requestCorrection(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        corrections.request(UserId.fromSubject(jwt.getSubject()));
    }

    @GetMapping("/me/export")
    @Operation(operationId = "exportMyData", summary = "Download the caller's data",
            description = "The data held about the caller, found by the token's `sub` (HU-05, LOPDP right of access): "
                    + "profile, consents, profile changes and blood type correction requests, with the account email "
                    + "and name of the token. Sent as a file that must not be cached. Creates nothing.")
    @ApiResponse(responseCode = "200", description = "The caller's data as a JSON file",
            headers = {
                    @Header(name = HttpHeaders.CONTENT_DISPOSITION,
                            description = "attachment; filename=\"yawar-my-data-<UTC date>.json\"",
                            schema = @Schema(type = "string")),
                    @Header(name = HttpHeaders.CACHE_CONTROL, description = "no-store", schema = @Schema(type = "string"))},
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = DataExportResponse.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has no donor role; empty body", content = @Content)
    @ApiResponse(responseCode = "404", description = "No profile yet: read it first with GET",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    ResponseEntity<DataExportResponse> export(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        var export = exportMyData.execute(UserId.fromSubject(jwt.getSubject()));
        // The file name carries no personal data: it ends up in the download history of the device.
        String filename = "yawar-my-data-" + LocalDate.ofInstant(export.exportedAt(), ZoneOffset.UTC) + ".json";
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(filename).build().toString())
                .body(DataExportResponse.from(export, jwt.getClaimAsString("email"), jwt.getClaimAsString("name")));
    }

    @DeleteMapping("/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteMyAccount", summary = "Delete the caller's account by anonymization",
            description = "Immediate and irreversible (HU-05, LOPDP right of deletion): personal and health data and the "
                    + "link to the account are removed, every consent is revoked (one `donors.consent.revoked` each) and "
                    + "the donation history stays without identity. The body repeats the email of the account. Only for "
                    + "donor accounts without a staff role or directory link. Repeating it changes nothing. The service "
                    + "then deletes the Keycloak account of the token's `sub`, retrying until Keycloak confirms; the "
                    + "client ends the session after the 204.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = DeleteAccountRequest.class))))
    @ApiResponse(responseCode = "204", description = "The account holds no data of the caller")
    @ApiResponse(responseCode = "400", description = "The body is not JSON",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token has no donor role or has a staff role (empty body), or "
            + "Keycloak says the account is federated, staff or no donor (`account-not-deletable`); nothing changes",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "The profile changed at the same time: nothing deleted, repeat the request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "The email is missing or is not the account's, or the token has no "
            + "email; nothing changes",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "`identity-unavailable`: Keycloak could not be asked about the "
            + "account; nothing changes, repeat the request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
    void delete(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                @RequestBody(required = false) DeleteAccountRequest request) {
        deleteMyAccount.execute(UserId.fromSubject(jwt.getSubject()), request == null ? null : request.email(),
                jwt.getClaimAsString("email"));
    }

    @Schema(description = "Confirmation of the deletion")
    record DeleteAccountRequest(
            @Schema(description = "Email of the account, typed by the donor", example = "ana@example.test",
                    requiredMode = Schema.RequiredMode.REQUIRED) String email) {

        /** The email stays out of logs. */
        @Override
        public String toString() {
            return "DeleteAccountRequest[…]";
        }
    }

    /** If-Match uses the strong comparison: a weak validator never matches. */
    private static boolean strongMatch(String header, String etag) {
        return Arrays.stream(header.split(",")).map(String::trim).anyMatch(etag::equals);
    }

    /** Keycloak emits the multivalued attribute as a list; a plain string or boolean is accepted too. */
    static boolean consentAccepted(Object claim) {
        if (claim instanceof Boolean b) {
            return b;
        }
        if (claim instanceof Collection<?> values) {
            return values.stream().anyMatch(v -> "accepted".equals(String.valueOf(v)) || "true".equals(String.valueOf(v)));
        }
        return claim != null && Arrays.asList("accepted", "true").contains(claim.toString());
    }

    static RegistrationSource source(String idp) {
        return "google".equalsIgnoreCase(idp) ? RegistrationSource.GOOGLE : RegistrationSource.PASSWORD;
    }

    private static boolean matches(String header, String etag) {
        if (header == null) {
            return false;
        }
        return Arrays.stream(header.split(",")).map(String::trim).map(v -> v.startsWith("W/") ? v.substring(2) : v)
                .anyMatch(v -> v.equals("*") || v.equals(etag));
    }
}
