package ec.yawar.campaigns.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.InvitationSettings;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** The key a donor is kept by: HMAC-SHA256 of the id with the secret of this service, in hexadecimal. */
class HmacDonorKeysTest {

    private static final String SECRET = "a-secret-of-the-tests-0123456789abcdef";
    private static final UUID DONOR = UUID.fromString("7d2f1c34-2b1e-4a7e-8e58-0d6b1f3f9a10");

    private final HmacDonorKeys keys = new HmacDonorKeys(new InvitationSettings(Duration.ofDays(30), SECRET));

    @Test
    void theKeyIsTheHmacSha256OfTheIdWithTheSecret() throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected = HexFormat.of().formatHex(mac.doFinal(DONOR.toString().getBytes(StandardCharsets.UTF_8)));

        assertThat(keys.of(DONOR)).isEqualTo(expected).hasSize(64).matches("[0-9a-f]+");
    }

    @Test
    void theSameDonorAlwaysGivesTheSameKey_andAnotherDonorAnother() {
        assertThat(keys.of(DONOR)).isNotEmpty().isEqualTo(keys.of(UUID.fromString(DONOR.toString())));
        assertThat(keys.of(UUID.randomUUID())).isNotEqualTo(keys.of(DONOR));
    }

    @Test
    void withAnotherSecretTheKeyIsAnother_andItNeverHoldsTheId() {
        HmacDonorKeys other = new HmacDonorKeys(
                new InvitationSettings(Duration.ofDays(30), "another-secret-of-the-tests-0123456789"));

        assertThat(other.of(DONOR)).hasSize(64).isNotEqualTo(keys.of(DONOR));
        assertThat(keys.of(DONOR)).hasSize(64).doesNotContain(DONOR.toString())
                .doesNotContain(DONOR.toString().replace("-", ""));
    }
}
