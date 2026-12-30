package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.Appointments;
import ec.yawar.campaigns.application.port.Contacts;
import ec.yawar.campaigns.application.port.DonorKeys;
import ec.yawar.campaigns.application.port.Invitations;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * A donor withdrew the permission to be contacted, or to have data processed at all: the contact is erased, the
 * invitations lose the key and the appointments become anonymous tallies, so what counted still counts and belongs to
 * nobody. Safe to repeat. A command that still waits in the outbox is stopped by ms-notifications, which checks the
 * consent just before sending.
 */
@Service
public class ForgetDonor {

    private final Contacts contacts;
    private final Invitations invitations;
    private final Appointments appointments;
    private final DonorKeys keys;

    ForgetDonor(Contacts contacts, Invitations invitations, Appointments appointments, DonorKeys keys) {
        this.contacts = contacts;
        this.invitations = invitations;
        this.appointments = appointments;
        this.keys = keys;
    }

    public void forget(UUID donorId) {
        String key = keys.of(donorId);
        contacts.forget(key);
        invitations.forgetDonor(key);
        appointments.forgetDonor(key);
    }
}
