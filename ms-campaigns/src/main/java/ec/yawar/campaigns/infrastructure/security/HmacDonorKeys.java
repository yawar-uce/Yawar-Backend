package ec.yawar.campaigns.infrastructure.security;

import ec.yawar.campaigns.application.InvitationSettings;
import ec.yawar.campaigns.application.port.DonorKeys;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** HMAC-SHA256 of the donor id with the secret of this service ({@code CAMPAIGNS_CONTACT_KEY}), in hexadecimal. */
@Component
public class HmacDonorKeys implements DonorKeys {

    private static final String ALGORITHM = "HmacSHA256";

    private final SecretKeySpec secret;

    public HmacDonorKeys(InvitationSettings settings) {
        this.secret = new SecretKeySpec(settings.contactKey().getBytes(StandardCharsets.UTF_8), ALGORITHM);
    }

    @Override
    public String of(UUID donorId) {
        try {
            // A Mac is not safe between threads: one per call.
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(secret);
            return HexFormat.of().formatHex(mac.doFinal(donorId.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is not available", e);
        }
    }
}
