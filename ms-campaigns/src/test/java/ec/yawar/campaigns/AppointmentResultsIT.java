package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.CampaignService;
import ec.yawar.campaigns.application.port.CampaignResults.Totals;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a campaign achieved (YAW-411): the appointments its invited donors booked between their invitation and the end
 * of the campaign, and the donations of those appointments. The events of ms-appointments arrive in any order.
 */
class AppointmentResultsIT extends ResultTests {

    private static final String APPOINTMENTS = "campaigns.appointments";
    private static final String BOOKED = "appointments.appointment.booked";
    private static final String CANCELLED = "appointments.appointment.cancelled";
    private static final String DONATION = "appointments.donation.recorded";
    private static final Instant LATER = NOW.plus(Duration.ofHours(1));

    @Autowired CampaignService campaigns;

    @Test
    void anAppointmentOfAnInvitedDonorCountsOnceAlsoWhenItIsMoved() {
        List<UUID> donors = donors(3);
        Campaign campaign = everybodyGotTheInvitation(donors);
        UUID appointment = UUID.randomUUID();
        Envelope booking = booked(appointment, donors.get(0), 0, LATER);

        deliver(APPOINTMENTS, booking);
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(3, 0, 3, 0, 1, 0));

        deliver(APPOINTMENTS, booking);
        deliver(APPOINTMENTS, cancelled(appointment, donors.get(0), 1, LATER.plusSeconds(60), "RESCHEDULED"));
        deliver(APPOINTMENTS, booked(appointment, donors.get(0), 1, LATER.plusSeconds(60)));
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(3, 0, 3, 0, 1, 0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DONOR", "POINT_CLOSED", "A_REASON_OF_TOMORROW"})
    void aCancelledAppointmentIsTakenBack(String reason) {
        List<UUID> donors = donors(2);
        Campaign campaign = everybodyGotTheInvitation(donors);
        UUID appointment = UUID.randomUUID();
        deliver(APPOINTMENTS, booked(appointment, donors.get(0), 0, LATER));
        assertThat(results.totals(campaign.id()).appointments()).isEqualTo(1);

        deliver(APPOINTMENTS, cancelled(appointment, donors.get(0), 1, LATER.plusSeconds(600), reason));

        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(2, 0, 2, 0, 0, 0));
    }

    @Test
    void theDonationOfThatAppointmentCountsAlsoWhenItComesAfterTheEnd() {
        List<UUID> donors = donors(2);
        Campaign campaign = everybodyGotTheInvitation(donors);
        UUID appointment = UUID.randomUUID();
        deliver(APPOINTMENTS, booked(appointment, donors.get(0), 0, LATER));
        moveClockTo(NOW.plus(Duration.ofDays(2)));
        campaigns.close(campaign.id(), OptionalLong.of(campaign.version()));

        deliver(APPOINTMENTS, donation(appointment, donors.get(0), 1, NOW.plus(Duration.ofDays(5))));

        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(2, 0, 2, 0, 1, 1));
    }

    @Test
    void onlyWhatWasBookedBetweenTheInvitationAndTheEndCounts() {
        List<UUID> donors = donors(4);
        Campaign campaign = everybodyGotTheInvitation(donors);
        Instant end = NOW.plus(Duration.ofDays(2));
        Envelope beforeTheEndButLate = booked(UUID.randomUUID(), donors.get(2), 0, end.minusSeconds(1));
        Envelope atTheEnd = booked(UUID.randomUUID(), donors.get(3), 0, end);
        deliver(APPOINTMENTS, booked(UUID.randomUUID(), donors.get(0), 0, NOW.minusSeconds(1)));
        moveClockTo(end);
        campaigns.close(campaign.id(), OptionalLong.of(campaign.version()));

        deliver(APPOINTMENTS, booked(UUID.randomUUID(), donors.get(1), 0, end.plusSeconds(1)));
        deliver(APPOINTMENTS, beforeTheEndButLate);
        deliver(APPOINTMENTS, atTheEnd);

        assertThat(results.totals(campaign.id()).appointments())
                .as("not the one booked before the invitation nor the one booked after the end").isEqualTo(2);
    }

    @Test
    void onlyTheAppointmentOfAnInvitationThatWentOutCounts() {
        List<UUID> donors = donors(3);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        ended(campaign, donors.get(0), "SENT");
        ended(campaign, donors.get(1), "FAILED");

        donors.forEach(donor -> deliver(APPOINTMENTS, booked(UUID.randomUUID(), donor, 0, LATER)));
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(3, 1, 1, 1, 1, 0));

        // The outcome of the third one arrives after the booking: it was invited after all.
        ended(campaign, donors.get(2), "SENT");
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(3, 0, 2, 1, 2, 0));
    }

    /** ms-appointments promises no order: the total is the same for every order the events arrive in. */
    @Test
    void whateverTheOrderOfArrivalTheTotalsAreTheSame() {
        Random random = new Random(411);
        for (int round = 0; round < 12; round++) {
            List<UUID> donors = donors(4);
            Campaign campaign = active(BloodType.O_NEG, UUID.randomUUID());
            deliver(COMMANDS, page(campaign, donors));
            donors.forEach(donor -> ended(campaign, donor, "SENT"));
            UUID kept = UUID.randomUUID();
            UUID given = UUID.randomUUID();
            UUID dropped = UUID.randomUUID();
            List<Envelope> events = new ArrayList<>(List.of(
                    booked(kept, donors.get(0), 0, LATER),
                    cancelled(kept, donors.get(0), 1, LATER.plusSeconds(60), "RESCHEDULED"),
                    booked(kept, donors.get(0), 1, LATER.plusSeconds(60)),
                    booked(given, donors.get(1), 0, LATER),
                    donation(given, donors.get(1), 1, LATER.plusSeconds(7200)),
                    booked(dropped, donors.get(2), 0, LATER),
                    cancelled(dropped, donors.get(2), 1, LATER.plusSeconds(60), "RESCHEDULED"),
                    booked(dropped, donors.get(2), 1, LATER.plusSeconds(60)),
                    cancelled(dropped, donors.get(2), 2, LATER.plusSeconds(120), "DONOR")));
            if (round == 0) {
                Collections.reverse(events);
            } else if (round > 1) {
                Collections.shuffle(events, random);
            }

            events.forEach(event -> deliver(APPOINTMENTS, event));

            assertThat(results.totals(campaign.id())).as("round %d", round).isEqualTo(new Totals(4, 0, 4, 0, 2, 1));
        }
    }

    /** No id of the appointment or of the donor: only keys, as in the invitations. */
    @Test
    void nothingIsKeptOfWhoWasNotInvitedAndNoIdOfWhoWas() {
        List<UUID> donors = donors(1);
        everybodyGotTheInvitation(donors);
        UUID stranger = UUID.randomUUID();
        UUID appointmentOfTheStranger = UUID.randomUUID();
        deliver(APPOINTMENTS, booked(appointmentOfTheStranger, stranger, 0, LATER));
        deliver(APPOINTMENTS, donation(appointmentOfTheStranger, stranger, 1, LATER.plusSeconds(7200)));
        assertThat(all("appointments")).isEmpty();

        UUID appointment = UUID.randomUUID();
        deliver(APPOINTMENTS, booked(appointment, donors.get(0), 0, LATER));

        assertThat(all("appointments")).singleElement().satisfies(stored -> assertThat(stored.getString("donorKey"))
                .as("how the appointments of a donor are found when the donor is forgotten").isEqualTo(key(donors.get(0))));
        for (String collection : List.of("appointments", "inbox", "campaigns")) {
            for (Document document : all(collection)) {
                assertThat(document.toJson()).as(collection).doesNotContain(appointment.toString(),
                        donors.get(0).toString(), stranger.toString(),
                        appointmentOfTheStranger.toString());
            }
        }
    }

    @Test
    void whatAForgottenDonorDidStillCounts_andNothingThatComesLaterDoes() {
        List<UUID> donors = donors(2);
        Campaign campaign = everybodyGotTheInvitation(donors);
        UUID appointment = UUID.randomUUID();
        deliver(APPOINTMENTS, booked(appointment, donors.get(0), 0, LATER));
        ObjectNode revoked = JSON.createObjectNode().put("donorId", donors.get(0).toString())
                .put("purpose", "DATA_PROCESSING").put("revokedAt", "2090-03-04T15:00:00Z");
        deliver("campaigns.donors", new Envelope(UUID.randomUUID(), "donors.consent.revoked", donors.get(0).toString(),
                7, Instant.now(), 1, "corr-" + UUID.randomUUID(), null, null, "ms-donors", revoked));
        assertThat(results.totals(campaign.id()).appointments()).isEqualTo(1);

        // Neither another appointment of that person nor the one that was followed: its total is frozen.
        deliver(APPOINTMENTS, booked(UUID.randomUUID(), donors.get(0), 0, LATER.plusSeconds(900)));
        assertThat(all("appointments")).hasSize(1);
        deliver(APPOINTMENTS, donation(appointment, donors.get(0), 1, LATER.plusSeconds(7200)));

        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(2, 0, 2, 0, 1, 0));
    }

    @Test
    void anEventThatBreaksItsContractIsDeadLettered() {
        List<UUID> donors = donors(1);
        Campaign campaign = everybodyGotTheInvitation(donors);
        while (rabbit.receive(APPOINTMENTS + ".dlq", 100) != null) {
            // left by an earlier test
        }
        Envelope withoutAppointment = booked(UUID.randomUUID(), donors.get(0), 0, LATER);
        ((ObjectNode) withoutAppointment.payload()).remove("appointmentId");
        Envelope withoutDonor = booked(UUID.randomUUID(), donors.get(0), 0, LATER);
        ((ObjectNode) withoutDonor.payload()).put("donorId", "someone");
        Envelope withoutReason = cancelled(UUID.randomUUID(), donors.get(0), 1, LATER, "DONOR");
        ((ObjectNode) withoutReason.payload()).remove("reason");
        List<Envelope> broken = List.of(withoutAppointment, withoutDonor, withoutReason);

        broken.forEach(event -> deliver(APPOINTMENTS, event));

        List<UUID> dead = new ArrayList<>();
        for (Message message = rabbit.receive(APPOINTMENTS + ".dlq", 5000); message != null;
                message = rabbit.receive(APPOINTMENTS + ".dlq", 500)) {
            dead.add(codec.read(message.getBody()).eventId());
        }
        assertThat(dead).containsExactlyInAnyOrderElementsOf(broken.stream().map(Envelope::eventId).toList());
        assertThat(results.totals(campaign.id()).appointments()).isZero();
    }

    @Test
    void theEventsArriveThroughTheBroker() throws Exception {
        List<UUID> donors = donors(3);
        Campaign campaign = everybodyGotTheInvitation(donors);
        UUID given = UUID.randomUUID();
        UUID dropped = UUID.randomUUID();

        rabbit.send("yawar.events", BOOKED, message(booked(given, donors.get(0), 0, LATER)));
        rabbit.send("yawar.events", BOOKED, message(booked(dropped, donors.get(1), 0, LATER)));
        rabbit.send("yawar.events", BOOKED, message(booked(UUID.randomUUID(), donors.get(2), 0, LATER)));
        rabbit.send("yawar.events", CANCELLED, message(cancelled(dropped, donors.get(1), 1, LATER.plusSeconds(5),
                "DONOR")));
        rabbit.send("yawar.events", DONATION, message(donation(given, donors.get(0), 1, LATER.plusSeconds(9))));

        Totals expected = new Totals(3, 0, 3, 0, 2, 1);
        long deadline = System.nanoTime() + PATIENCE.toNanos();
        while (!expected.equals(results.totals(campaign.id())) && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertThat(results.totals(campaign.id())).isEqualTo(expected);
    }

    /** A campaign whose invitations all went out, a moment ago. */
    private Campaign everybodyGotTheInvitation(List<UUID> donors) {
        Campaign campaign = invited(BloodType.O_NEG, donors);
        donors.forEach(donor -> ended(campaign, donor, "SENT"));
        return campaign;
    }

    private Envelope booked(UUID appointment, UUID donor, long version, Instant at) {
        ObjectNode payload = place(appointment, donor);
        payload.put("startsAt", "2090-03-10T14:30:00Z").put("pointName", "Centro Norte");
        return event(BOOKED, appointment, version, at, payload);
    }

    private Envelope cancelled(UUID appointment, UUID donor, long version, Instant at, String reason) {
        return event(CANCELLED, appointment, version, at, place(appointment, donor).put("reason", reason));
    }

    private Envelope donation(UUID appointment, UUID donor, long version, Instant at) {
        ObjectNode payload = JSON.createObjectNode().put("donationId", UUID.randomUUID().toString())
                .put("appointmentId", appointment.toString()).put("donorId", donor.toString())
                .put("pointId", POINT.toString()).put("donatedAt", at.toString()).put("date", "2090-03-10");
        return event(DONATION, appointment, version, at, payload);
    }

    private static ObjectNode place(UUID appointment, UUID donor) {
        return JSON.createObjectNode().put("appointmentId", appointment.toString()).put("donorId", donor.toString())
                .put("slotId", UUID.randomUUID().toString()).put("pointId", POINT.toString()).put("date", "2090-03-10");
    }

    private static Envelope event(String type, UUID appointment, long version, Instant at, ObjectNode payload) {
        return new Envelope(UUID.randomUUID(), type, appointment.toString(), version, at, 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-appointments", payload);
    }
}
