package ec.yawar.notifications.infrastructure.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ContactCipherTest {

    private static final String KEY = "a-key-of-the-tests-with-32-chars-or-more";
    private static final UUID DONOR = UUID.randomUUID();
    private final ContactCipher cipher = new ContactCipher(KEY, "v1");

    @Test
    void whatWasSealedOpensAgainAndIsNotReadable() {
        byte[] stored = cipher.seal(DONOR, "email", "persona@example.com");

        assertThat(cipher.open(DONOR, "email", stored)).isEqualTo("persona@example.com");
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("persona");
        assertThat(cipher.seal(DONOR, "email", "persona@example.com")).as("a new IV each time").isNotEqualTo(stored);
    }

    @Test
    void aValueDoesNotOpenForAnotherDonorAnotherFieldNorAnotherKey() {
        byte[] stored = cipher.seal(DONOR, "email", "persona@example.com");

        assertThatThrownBy(() -> cipher.open(UUID.randomUUID(), "email", stored)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.open(DONOR, "chat", stored)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ContactCipher(KEY + "x", "v1").open(DONOR, "email", stored))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ContactCipher(KEY, "v2").open(DONOR, "email", stored))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("v1");
        stored[stored.length - 1] ^= 1;
        assertThatThrownBy(() -> cipher.open(DONOR, "email", stored)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aShortKeyDoesNotStart() {
        assertThatThrownBy(() -> new ContactCipher("short", "v1")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("NOTIFICATIONS_CONTACT_KEY").hasMessageNotContaining("short");
    }

    @Test
    void theRetentionHasAKeyOfItsOwn() {
        String contactKey = "k".repeat(32);

        assertThatThrownBy(() -> ContactCipher.lookback(contactKey, contactKey))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("NOTIFICATIONS_LOOKBACK_KEY");
        assertThatThrownBy(() -> ContactCipher.lookback("", contactKey))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("NOTIFICATIONS_LOOKBACK_KEY");
    }
}
