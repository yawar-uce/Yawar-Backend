package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.port.CampaignResults.Totals;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

/**
 * An appointment booked before its donor was invited and moved after it: it was not booked because of the campaign,
 * whichever of its two bookings is processed first (YAW-430).
 */
class AppointmentOrderIT extends ResultTests {

    private static final String APPOINTMENTS = "campaigns.appointments";

    @Test
    void aMoveProcessedBeforeTheBookingThatPrecededTheInvitationCountsForNothing_asInTheOtherOrder() {
        List<UUID> donors = donors(2);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        donors.forEach(donor -> ended(campaign, donor, "SENT"));
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        // In the order they happened, for one donor.
        deliver(APPOINTMENTS, booked(first, donors.get(0), 0, Duration.ofHours(-1)));
        deliver(APPOINTMENTS, booked(first, donors.get(0), 1, Duration.ofHours(1)));
        assertThat(results.totals(campaign.id())).as("in the order they happened")
                .isEqualTo(new Totals(2, 0, 2, 0, 0, 0));

        // The move first, for the other.
        deliver(APPOINTMENTS, booked(second, donors.get(1), 1, Duration.ofHours(1)));
        deliver(APPOINTMENTS, booked(second, donors.get(1), 0, Duration.ofHours(-1)));
        assertThat(results.totals(campaign.id())).as("the move first").isEqualTo(new Totals(2, 0, 2, 0, 0, 0));
    }

    private Envelope booked(UUID appointment, UUID donor, long version, Duration afterTheInvitation) {
        ObjectNode payload = JSON.createObjectNode().put("appointmentId", appointment.toString())
                .put("donorId", donor.toString()).put("slotId", UUID.randomUUID().toString())
                .put("pointId", POINT.toString()).put("date", "2090-03-10");
        return new Envelope(UUID.randomUUID(), "appointments.appointment.booked", appointment.toString(), version,
                NOW.plus(afterTheInvitation), 1, "corr-" + UUID.randomUUID(), null, null, "ms-appointments", payload);
    }
}
