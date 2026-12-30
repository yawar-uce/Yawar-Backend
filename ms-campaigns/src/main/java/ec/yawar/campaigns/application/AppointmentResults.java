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
 * then. It is decided while the booking is processed, with the instant the event carries, and only the decision is
 * kept: the first booking is the one of the lowest version, so every order of arrival gives the same totals. Of a
 * donor no invitation names, nothing is kept.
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
        follow(appointmentId, donorId, at, track -> track.booked(version));
    }

    /** The donor or the point gave the place back; a move is not told here. */
    public void cancelled(UUID appointmentId, UUID donorId, long version, Instant at) {
        follow(appointmentId, donorId, at, track -> track.cancelled(version));
    }

    public void donated(UUID appointmentId, UUID donorId, Instant at) {
        follow(appointmentId, donorId, at, AppointmentTrack::donated);
    }

    /** Runs inside the transaction of the consumer. The ids and the instant are used here and not kept. */
    private void follow(UUID appointmentId, UUID donorId, Instant at, UnaryOperator<AppointmentTrack> event) {
        String key = keys.of(appointmentId);
        String donorKey = keys.of(donorId);
        Optional<Followed> known = appointments.find(key);
        Optional<UUID> related = known.map(Followed::relatedCampaignId).or(() -> invitations.latestCampaign(donorKey));
        if (known.isEmpty() && related.isEmpty()) {
            // Nobody invited this donor: nothing is kept. A booking older than the invitation of an invited donor is
            // kept, counting for nothing, so that a later move is not taken for the first booking.
            return;
        }
        AppointmentTrack before = known.map(Followed::track).orElseGet(() -> AppointmentTrack.unknown(key));
        AppointmentTrack after = event.apply(before);
        Attribution attribution = known.map(Followed::attribution).orElse(null);
        if (!Objects.equals(after.bookedVersion(), before.bookedVersion())) {
            // This event is the earliest booking seen: its instant decides, and only the decision is kept.
            attribution = attribute(donorKey, at);
        }
        if (known.isEmpty() || !after.equals(before) || !Objects.equals(attribution, known.get().attribution())) {
            appointments.save(new Followed(after, attribution, donorKey,
                    attribution == null ? related.orElse(null) : null));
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
