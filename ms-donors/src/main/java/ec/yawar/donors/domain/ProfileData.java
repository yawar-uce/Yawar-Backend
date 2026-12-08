package ec.yawar.donors.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The complementary profile (ADR-012): every field is optional to browse and book, the mandatory ones are required to
 * record a donation (RN-11): birth date and sex. Weight stays optional (the medical assessment is out of scope and
 * health data is minimized, LOPDP); so does the declared blood type, which staff confirm at donation (RN-10).
 */
public record ProfileData(
        LocalDate birthDate,
        Sex sex,
        BigDecimal weightKg,
        UUID preferredPointId,
        BloodType bloodType,
        Contact contact) {

    private static final BigDecimal MAX_WEIGHT = new BigDecimal("500");

    public ProfileData {
        if (weightKg != null && (weightKg.signum() <= 0 || weightKg.compareTo(MAX_WEIGHT) >= 0
                || weightKg.stripTrailingZeros().scale() > 2)) {
            throw new IllegalArgumentException("weight must be positive, under 500 kg, with at most two decimals");
        }
        weightKg = weightKg == null ? null : weightKg.setScale(2, RoundingMode.UNNECESSARY);
        contact = contact == null ? Contact.none() : contact;
    }

    public static ProfileData empty() {
        return new ProfileData(null, null, null, null, null, null);
    }

    /** Names of the mandatory fields that have no value yet. */
    public List<String> missingFields() {
        List<String> missing = new ArrayList<>();
        if (birthDate == null) {
            missing.add("birthDate");
        }
        if (sex == null) {
            missing.add("sex");
        }
        return List.copyOf(missing);
    }

    public boolean isComplete() {
        return missingFields().isEmpty();
    }

    public ProfileData withBloodType(BloodType type) {
        return new ProfileData(birthDate, sex, weightKg, preferredPointId, type, contact);
    }

    /** The fields whose value differs from {@code before}, each with the value it had there. */
    public List<ProfileChange> changesSince(ProfileData before) {
        List<ProfileChange> changes = new ArrayList<>();
        diff(changes, "birthDate", before.birthDate, birthDate);
        diff(changes, "sex", before.sex, sex);
        diff(changes, "weightKg", before.weightKg, weightKg);
        diff(changes, "preferredPointId", before.preferredPointId, preferredPointId);
        diff(changes, "bloodType", label(before.bloodType), label(bloodType));
        diff(changes, "phone", before.contact.phone(), contact.phone());
        diff(changes, "telegramUsername", before.contact.telegramUsername(), contact.telegramUsername());
        diff(changes, "preferredChannel", before.contact.preferredChannel(), contact.preferredChannel());
        return List.copyOf(changes);
    }

    private static String label(BloodType type) {
        return type == null ? null : type.label();
    }

    private static void diff(List<ProfileChange> changes, String field, Object before, Object after) {
        if (!Objects.equals(before, after)) {
            changes.add(new ProfileChange(field, before == null ? null : before.toString()));
        }
    }

    /** Personal and health data never reach a log. */
    @Override
    public String toString() {
        return "ProfileData[missingFields=" + missingFields() + "]";
    }
}
