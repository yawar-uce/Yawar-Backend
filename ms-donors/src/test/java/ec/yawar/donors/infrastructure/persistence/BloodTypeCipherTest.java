package ec.yawar.donors.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.DonorId;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class BloodTypeCipherTest {

    private final BloodTypeCipher cipher = new BloodTypeCipher(secret(), "v1");
    private final DonorId donor = DonorId.newId();

    @ParameterizedTest
    @EnumSource(BloodType.class)
    void encryptsAndDecryptsEveryType(BloodType type) {
        byte[] stored = cipher.encrypt(donor, type);

        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain(type.label(), type.name());
        // 12 bytes of IV + 3 of padded value + 16 of tag, whatever the type.
        assertThat(stored).hasSize(31);
        assertThat(cipher.decrypt(donor, stored, "v1")).isEqualTo(type);
    }

    @Test
    void theSameValueNeverGivesTheSameCiphertext() {
        assertThat(cipher.encrypt(donor, BloodType.O_POSITIVE))
                .isNotEqualTo(cipher.encrypt(donor, BloodType.O_POSITIVE));
    }

    @Test
    void aCiphertextCopiedToAnotherDonorDoesNotDecrypt() {
        byte[] stored = cipher.encrypt(donor, BloodType.A_NEGATIVE);

        assertThatThrownBy(() -> cipher.decrypt(DonorId.newId(), stored, "v1"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void alteredDataAnotherKeyOrAnUnknownKeyIdAreRejected() {
        byte[] stored = cipher.encrypt(donor, BloodType.B_POSITIVE);
        byte[] altered = Arrays.copyOf(stored, stored.length);
        altered[altered.length - 1] ^= 1;

        assertThatThrownBy(() -> cipher.decrypt(donor, altered, "v1")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new BloodTypeCipher(secret(), "v1").decrypt(donor, stored, "v1"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt(donor, stored, "v2")).hasMessageContaining("v2");
    }

    @Test
    void aShortSecretStopsTheService() {
        assertThatThrownBy(() -> new BloodTypeCipher("short", "v1")).hasMessageContaining("DONORS_BLOOD_TYPE_KEY");
    }

    private static String secret() {
        return UUID.randomUUID() + "-" + UUID.randomUUID();
    }
}
