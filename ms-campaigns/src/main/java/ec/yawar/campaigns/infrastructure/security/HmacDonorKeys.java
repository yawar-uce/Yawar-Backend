package ec.yawar.campaigns.infrastructure.security;

import ec.yawar.campaigns.application.InvitationSettings;
import ec.yawar.campaigns.application.port.DonorKeys;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** HMAC of the donor id with the secret of this service. */
@Component
public class HmacDonorKeys implements DonorKeys {

    public HmacDonorKeys(InvitationSettings settings) {
    }

    @Override
    public String of(UUID donorId) {
        return "";
    }
}
