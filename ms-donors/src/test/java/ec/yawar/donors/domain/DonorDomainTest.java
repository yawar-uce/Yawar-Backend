package ec.yawar.donors.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DonorDomainTest {

    private static final Instant NOW = Instant.parse("2026-11-25T10:00:00Z");

    @Test
    void registeredDonorIsIncompleteAtVersionZero() {
        Donor donor = Donor.register(new UserId(UUID.randomUUID()));

        assertThat(donor.profileComplete()).isFalse();
        assertThat(donor.version()).isZero();
    }

    @Test
    void anotherBloodTypeThanTheConfirmedOneIsRejected() {
        Donor confirmed = Donor.register(new UserId(UUID.randomUUID())).confirmBloodType(BloodType.A_POSITIVE);

        assertThatThrownBy(() -> confirmed.edit(ProfileData.empty().withBloodType(BloodType.O_NEGATIVE)))
                .isInstanceOf(BloodTypeConfirmedException.class);
    }

    @Test
    void anEditWithoutBloodTypeKeepsTheConfirmedOne() {
        Donor confirmed = Donor.register(new UserId(UUID.randomUUID())).confirmBloodType(BloodType.A_POSITIVE);

        Donor edited = confirmed.edit(ProfileData.empty());

        assertThat(edited.bloodType()).isEqualTo(BloodType.A_POSITIVE);
        assertThat(edited.bloodTypeConfirmed()).isTrue();
        assertThat(edited.version()).isEqualTo(confirmed.version() + 1);
    }

    @Test
    void aBloodTypeCanBeConfirmedOnAProfileThatHadNone() {
        Donor donor = Donor.register(new UserId(UUID.randomUUID()));

        Donor confirmed = donor.confirmBloodType(BloodType.B_NEGATIVE);

        assertThat(confirmed.bloodType()).isEqualTo(BloodType.B_NEGATIVE);
        assertThat(confirmed.bloodTypeConfirmed()).isTrue();
        assertThat(confirmed.version()).isEqualTo(1);
    }

    @Test
    void nothingCanBeConfirmedWithoutABloodType() {
        assertThatThrownBy(() -> new Donor(DonorId.newId(), new UserId(UUID.randomUUID()), ProfileData.empty(), 0, true))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void grantedConsentIsActiveAndRevokedOneIsNot() {
        Consent granted = Consent.grant(ConsentPurpose.DATA_PROCESSING, "2026-1", NOW);

        assertThat(granted.isActive()).isTrue();
        assertThat(new Consent(ConsentPurpose.DATA_PROCESSING, "2026-1", NOW, NOW.plusSeconds(1)).isActive()).isFalse();
    }

    @Test
    void consentRejectsBlankPolicyVersionAndRevocationBeforeGrant() {
        assertThatThrownBy(() -> Consent.grant(ConsentPurpose.DATA_PROCESSING, " ", NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Consent(ConsentPurpose.DATA_PROCESSING, "1", NOW, NOW.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void donorRegisteredCarriesNoIdentityData() {
        UserId user = new UserId(UUID.randomUUID());
        Donor donor = Donor.register(user);

        DonorRegistered event = DonorRegistered.of(donor, RegistrationSource.GOOGLE,
                Consent.grant(ConsentPurpose.DATA_PROCESSING, "2026-1", NOW), false);

        assertThat(event.donorId()).isEqualTo(donor.id().value());
        assertThat(event.registrationSource()).isEqualTo(RegistrationSource.GOOGLE);
        assertThat(event.toString()).doesNotContain(user.toString());
        assertThat(DonorRegistered.class.getRecordComponents()).extracting("name")
                .containsExactly("donorId", "registrationSource", "consentPurposes", "policyVersion", "registeredAt",
                        "testAccount");
    }
}
