package ec.yawar.donors.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ConsentTest {

    private static final Instant GRANTED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant REVOKED = GRANTED.plusSeconds(60);

    private final Consent granted = Consent.grant(ConsentPurpose.COMMUNICATIONS, "2026-1", GRANTED);

    @Test
    void revokingKeepsTheEvidenceOfTheGrant() {
        Consent revoked = granted.revoke(REVOKED);

        assertThat(revoked).isEqualTo(new Consent(ConsentPurpose.COMMUNICATIONS, "2026-1", GRANTED, REVOKED));
        assertThat(revoked.isActive()).isFalse();
        assertThat(granted.isActive()).isTrue();
    }

    @Test
    void revokingTwiceDoesNotMoveTheRevocationDate() {
        Consent revoked = granted.revoke(REVOKED);

        assertThat(revoked.revoke(REVOKED.plusSeconds(60))).isEqualTo(revoked);
    }

    @Test
    void aRevocationBeforeTheGrantIsRejected() {
        assertThatThrownBy(() -> granted.revoke(GRANTED.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRevocationWithoutADateIsRejected() {
        assertThatThrownBy(() -> granted.revoke(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void onlyTheDataProcessingConsentCannotBeRevoked() {
        assertThat(ConsentPurpose.DATA_PROCESSING.revocable()).isFalse();
        assertThat(ConsentPurpose.COMMUNICATIONS.revocable()).isTrue();
    }

    @Test
    void consentRevokedCarriesOnlyWhatItsContractDeclares() {
        assertThat(ConsentRevoked.class.getRecordComponents()).extracting("name")
                .containsExactly("donorId", "purpose", "revokedAt");
    }
}
