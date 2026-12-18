package ec.yawar.donors.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProfileDataTest {

    private static final LocalDate BIRTH = LocalDate.of(1995, 4, 2);
    private static final BigDecimal WEIGHT = new BigDecimal("61.50");

    @Test
    void aNewDonorMissesTheTwoMandatoryFields() {
        Donor donor = Donor.register(new UserId(UUID.randomUUID()));

        assertThat(donor.profileComplete()).isFalse();
        assertThat(donor.profile().missingFields()).containsExactly("birthDate", "sex");
    }

    @Test
    void theProfileIsCompleteWithoutTheOptionalFields() {
        assertThat(new ProfileData(BIRTH, Sex.FEMALE, null, null, null, null).isComplete()).isTrue();
        assertThat(new ProfileData(BIRTH, null, WEIGHT, UUID.randomUUID(), BloodType.O_POSITIVE, null).missingFields())
                .containsExactly("sex");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "500", "60.123"})
    void anImpossibleWeightIsRejected(String weight) {
        BigDecimal value = new BigDecimal(weight);

        assertThatThrownBy(() -> new ProfileData(BIRTH, Sex.MALE, value, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theTextFormShowsNoValues() {
        Donor donor = new Donor(DonorId.newId(), new UserId(UUID.randomUUID()),
                new ProfileData(BIRTH, Sex.MALE, WEIGHT, null, BloodType.AB_NEGATIVE, null), 1);

        assertThat(donor.toString() + donor.profile()).doesNotContain("1995", "61.5", "AB_NEGATIVE", "MALE");
    }
}
