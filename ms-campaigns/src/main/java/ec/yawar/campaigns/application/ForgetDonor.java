package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.Contacts;
import ec.yawar.campaigns.application.port.DonorKeys;
import ec.yawar.campaigns.application.port.Invitations;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** A donor withdrew the permission to be contacted, or to have data processed at all. */
@Service
public class ForgetDonor {

    ForgetDonor(Contacts contacts, Invitations invitations, DonorKeys keys) {
    }

    public void forget(UUID donorId) {
    }
}
