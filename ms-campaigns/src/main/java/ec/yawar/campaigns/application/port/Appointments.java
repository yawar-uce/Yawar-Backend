package ec.yawar.campaigns.application.port;

import ec.yawar.campaigns.domain.AppointmentTrack;
import java.util.Optional;
import java.util.UUID;

/** The appointments of invited donors that this service follows, by a keyed hash: never the appointment, never who. */
public interface Appointments {

    /** The invitation, and so the campaign, an appointment counts for. */
    record Attribution(UUID invitationId, UUID campaignId) {
    }

    /** @param attribution null while it counts for no campaign */
    record Followed(AppointmentTrack track, Attribution attribution) {
    }

    Optional<Followed> find(String key);

    void save(Followed appointment);
}
