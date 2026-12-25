package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.Appointments;
import ec.yawar.campaigns.application.port.Appointments.Attribution;
import ec.yawar.campaigns.application.port.Appointments.Followed;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.DonorKeys;
import ec.yawar.campaigns.application.port.Invitations;
import ec.yawar.campaigns.domain.AppointmentTrack;
import ec.yawar.campaigns.domain.Campaign;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.springframework.stereotype.Service;

/**
 * Follows the appointments of the donors a campaign invited, to count what the campaign achieved. An appointment counts
 * for the campaign of the last invitation its donor had when it was first booked, if that campaign had not ended by
 * then. That is decided by the instants the events carry and never by when they arrive, so every order of arrival
 * gives the same totals. Of a donor nobody invited nothing is kept.
 */
@Service
public class AppointmentResults {

    private final Appointments appointments;
    private final Invitations invitations;
    private final CampaignStore campaigns;
    private final DonorKeys keys;

    AppointmentResults(Appointments appointments, Invitations invitations, CampaignStore campaigns, DonorKeys keys) {
        this.appointments = appointments;
        this.invitations = invitations;
        this.campaigns = campaigns;
        this.keys = keys;
    }

    /** A booking or a move. @param version the version of the appointment after it */
    public void booked(UUID appointmentId, UUID donorId, long version, Instant at) {
        follow(appointmentId, donorId, at, track -> track.booked(version, at));
    }

    /** The donor or the point gave the place back; a move is not told here. */
    public void cancelled(UUID appointmentId, UUID donorId, long version, Instant at) {
        follow(appointmentId, donorId, at, track -> track.cancelled(version));
    }

    public void donated(UUID appointmentId, UUID donorId, Instant at) {
        follow(appointmentId, donorId, at, AppointmentTrack::donated);
    }

    /** Runs inside the transaction of the consumer. The ids are used here and not kept. */
    private void follow(UUID appointmentId, UUID donorId, Instant at, UnaryOperator<AppointmentTrack> event) {
        String key = keys.of(appointmentId);
        String donorKey = keys.of(donorId);
        Optional<Followed> known = appointments.find(key);
        if (known.isEmpty() && invitations.latest(donorKey, at).isEmpty()) {
            // Nobody had invited this donor by then: no campaign can count it, whatever arrives later.
            return;
        }
        AppointmentTrack before = known.map(Followed::track).orElseGet(() -> AppointmentTrack.unknown(key));
        AppointmentTrack after = event.apply(before);
        Attribution attribution = known.map(Followed::attribution).orElse(null);
        if (!Objects.equals(after.bookedAt(), before.bookedAt())) {
            attribution = attribute(donorKey, after.bookedAt());
        }
        if (known.isEmpty() || !after.equals(before) || !Objects.equals(attribution, known.get().attribution())) {
            appointments.save(new Followed(after, attribution));
        }
    }

    private Attribution attribute(String donorKey, Instant bookedAt) {
        return invitations.latest(donorKey, bookedAt)
                .filter(invitation -> campaigns.find(invitation.campaignId())
                        .filter(campaign -> !endedBefore(campaign, bookedAt)).isPresent())
                .map(invitation -> new Attribution(invitation.id(), invitation.campaignId())).orElse(null);
    }

    private static boolean endedBefore(Campaign campaign, Instant instant) {
        Instant end = campaign.closedAt() != null ? campaign.closedAt() : campaign.cancelledAt();
        return end != null && end.isBefore(instant);
    }
}
