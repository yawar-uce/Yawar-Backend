package ec.yawar.donors.interfaces.rest;

import ec.yawar.donors.application.DonorProfile;
import ec.yawar.donors.domain.ProfileData;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** The donor as returned to its owner by the {@code /api/v1/donors/me} endpoints. */
@Schema(description = "The caller's donor profile with its active consents",
        requiredProperties = {"id", "bloodType", "bloodTypeConfirmed", "birthDate", "sex", "weightKg",
                "preferredPointId", "phone", "telegramUsername", "preferredChannel", "profileComplete",
                "missingFields", "nextEligibleDate", "consents"})
public record DonorResponse(
        @Schema(description = "Donor id") UUID id,
        @Schema(description = "Blood type of the caller; null until it is provided", example = "O+",
                allowableValues = {"O-", "O+", "A-", "A+", "B-", "B+", "AB-", "AB+"}, nullable = true)
        String bloodType,
        @Schema(description = "True once staff confirmed the blood type: it is then read-only for the donor")
        boolean bloodTypeConfirmed,
        @Schema(description = "Date of birth; null until provided", nullable = true) LocalDate birthDate,
        @Schema(description = "Sex, used for the donation interval; null until provided",
                allowableValues = {"FEMALE", "MALE"}, nullable = true) String sex,
        @Schema(description = "Weight in kilograms, optional; null until provided", nullable = true) BigDecimal weightKg,
        @Schema(description = "Preferred donation point; null until chosen", nullable = true) UUID preferredPointId,
        @Schema(description = "Phone; null until provided", nullable = true) String phone,
        @Schema(description = "Telegram username without the @; null until provided", nullable = true)
        String telegramUsername,
        @Schema(description = "Preferred contact channel; null until chosen",
                allowableValues = {"TELEGRAM", "EMAIL", "PUSH"}, nullable = true) String preferredChannel,
        @Schema(description = "True when no mandatory field is missing") boolean profileComplete,
        @Schema(description = "Mandatory fields still empty; needed only to record a donation",
                example = "[\"sex\"]") List<String> missingFields,
        @Schema(description = "First date (America/Guayaquil) the donor may donate again while the minimum interval "
                + "between donations (RN-01) is running; null when the donor may donate now", nullable = true)
        LocalDate nextEligibleDate,
        @Schema(description = "Active consents, one per purpose") List<ConsentView> consents) {

    @Schema(description = "An active consent",
            requiredProperties = {"purpose", "policyVersion", "grantedAt"})
    public record ConsentView(
            @Schema(description = "Purpose the donor consented to", allowableValues = {"DATA_PROCESSING", "COMMUNICATIONS"})
            String purpose,
            @Schema(description = "Version of the privacy policy that was accepted", example = "2026-1") String policyVersion,
            @Schema(description = "When the consent was granted") Instant grantedAt) {
    }

    /** @param nextEligibleDate null unless a deferral is running */
    static DonorResponse from(DonorProfile p, LocalDate nextEligibleDate) {
        ProfileData data = p.donor().profile();
        return new DonorResponse(p.donor().id().value(),
                data.bloodType() == null ? null : data.bloodType().label(), p.donor().bloodTypeConfirmed(),
                data.birthDate(),
                data.sex() == null ? null : data.sex().name(), data.weightKg(), data.preferredPointId(),
                data.contact().phone(), data.contact().telegramUsername(),
                data.contact().preferredChannel() == null ? null : data.contact().preferredChannel().name(),
                data.isComplete(), data.missingFields(), nextEligibleDate,
                p.consents().stream().filter(c -> c.isActive())
                        .map(c -> new ConsentView(c.purpose().name(), c.policyVersion(), c.grantedAt())).toList());
    }

    /** Health data stays out of logs. */
    @Override
    public String toString() {
        return "DonorResponse[id=" + id + ", profileComplete=" + profileComplete + "]";
    }
}
