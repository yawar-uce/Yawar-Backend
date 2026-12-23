package ec.yawar.donors.interfaces.rest;

import ec.yawar.donors.application.ExportMyDataUseCase.DataExport;
import ec.yawar.donors.domain.ProfileData;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** The file of {@code GET /api/v1/donors/me/export}. Every part with personal data keeps it out of {@code toString}. */
@Schema(description = "Everything held about the caller",
        requiredProperties = {"exportedAt", "account", "profile", "bloodTypeConfirmedAt", "lastDonationDate",
                "nextEligibleDate", "consents", "profileChanges", "bloodTypeCorrectionRequests"})
public record DataExportResponse(
        @Schema(description = "When this file was produced") Instant exportedAt,
        @Schema(description = "Account data from the access token; this service does not store it") Account account,
        @Schema(description = "The donor profile") Profile profile,
        @Schema(description = "Since when staff have confirmed the blood type; null while unconfirmed", nullable = true)
        Instant bloodTypeConfirmedAt,
        @Schema(description = "Date of the latest donation recorded at a donation point; null if there is none",
                nullable = true) LocalDate lastDonationDate,
        @Schema(description = "First date the donor may donate again while the minimum interval between donations "
                + "(RN-01) is running; null when the donor may donate now", nullable = true) LocalDate nextEligibleDate,
        @Schema(description = "All consents, active and revoked, oldest first") List<ConsentEntry> consents,
        @Schema(description = "Changes to the profile, oldest first") List<Change> profileChanges,
        @Schema(description = "Blood type correction requests, oldest first")
        List<CorrectionRequest> bloodTypeCorrectionRequests) {

    @Schema(name = "ExportedAccount",
            requiredProperties = {"email", "name"})
    public record Account(
            @Schema(description = "Email of the account; null if the token has none", nullable = true) String email,
            @Schema(description = "Name of the account; null if none was given", nullable = true) String name) {

        @Override
        public String toString() {
            return "Account[…]";
        }
    }

    @Schema(name = "ExportedProfile",
            requiredProperties = {"id", "bloodType", "bloodTypeConfirmed", "birthDate", "sex", "weightKg",
                    "preferredPointId", "phone", "telegramUsername", "preferredChannel"})
    public record Profile(
            @Schema(description = "Donor id") UUID id,
            @Schema(description = "Blood type; null if never provided", example = "O+", nullable = true)
            String bloodType,
            @Schema(description = "True once staff confirmed the blood type") boolean bloodTypeConfirmed,
            @Schema(nullable = true) LocalDate birthDate,
            @Schema(allowableValues = {"FEMALE", "MALE"}, nullable = true) String sex,
            @Schema(description = "Weight in kilograms", nullable = true) BigDecimal weightKg,
            @Schema(description = "Preferred donation point", nullable = true) UUID preferredPointId,
            @Schema(nullable = true) String phone,
            @Schema(description = "Telegram username without the @", nullable = true) String telegramUsername,
            @Schema(allowableValues = {"TELEGRAM", "EMAIL", "PUSH"}, nullable = true) String preferredChannel) {

        @Override
        public String toString() {
            return "Profile[id=" + id + "]";
        }
    }

    @Schema(name = "ExportedConsent",
            requiredProperties = {"purpose", "policyVersion", "grantedAt", "revokedAt"})
    public record ConsentEntry(
            @Schema(allowableValues = {"DATA_PROCESSING", "COMMUNICATIONS"}) String purpose,
            @Schema(description = "Version of the privacy policy that was accepted", example = "2026-1")
            String policyVersion,
            Instant grantedAt,
            @Schema(description = "Null while the consent is active", nullable = true) Instant revokedAt) {
    }

    @Schema(name = "ExportedProfileChange",
            requiredProperties = {"field", "previousValue", "changedBy", "changedAt"})
    public record Change(
            @Schema(description = "Field that changed", example = "phone") String field,
            @Schema(description = "Value it had before; null if it was empty", nullable = true) String previousValue,
            @Schema(description = "Who changed it: the donor or staff, never which member of staff",
                    allowableValues = {"SELF", "STAFF"}) String changedBy,
            Instant changedAt) {

        @Override
        public String toString() {
            return "Change[field=" + field + "]";
        }
    }

    @Schema(name = "ExportedCorrectionRequest",
            requiredProperties = {"requestedAt", "resolvedAt"})
    public record CorrectionRequest(
            Instant requestedAt,
            @Schema(description = "When staff answered it; null while open", nullable = true) Instant resolvedAt) {
    }

    static DataExportResponse from(DataExport export, String email, String name) {
        ProfileData data = export.donor().profile();
        Profile profile = new Profile(export.donor().id().value(),
                data.bloodType() == null ? null : data.bloodType().label(), export.donor().bloodTypeConfirmed(),
                data.birthDate(), data.sex() == null ? null : data.sex().name(), data.weightKg(),
                data.preferredPointId(), data.contact().phone(), data.contact().telegramUsername(),
                data.contact().preferredChannel() == null ? null : data.contact().preferredChannel().name());
        return new DataExportResponse(export.exportedAt(), new Account(email, name), profile,
                export.bloodTypeConfirmedAt(), export.lastDonationDate(), export.nextEligibleDate(),
                export.consents().stream()
                        .map(c -> new ConsentEntry(c.purpose().name(), c.policyVersion(), c.grantedAt(), c.revokedAt()))
                        .toList(),
                export.changes().stream()
                        .map(c -> new Change(c.change().field(), c.change().previousValue(), c.changedBy().name(),
                                c.at()))
                        .toList(),
                export.corrections().stream()
                        .map(r -> new CorrectionRequest(r.requestedAt(), r.resolvedAt()))
                        .toList());
    }

    @Override
    public String toString() {
        return "DataExportResponse[donor=" + profile.id() + ", exportedAt=" + exportedAt + "]";
    }
}
