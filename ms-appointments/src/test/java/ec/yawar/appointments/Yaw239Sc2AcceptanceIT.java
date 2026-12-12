package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/**
 * YAW-239 scenario 2 (HU-03, RN-01, P6): given two donors book the last place of a slot at the same time, when both
 * requests arrive, then only one succeeds and the other gets 409 slot-full: no overbooking. Real parallel requests
 * through the whole stack against PostgreSQL; the requests of a round start at the same instant (barrier) and only the
 * database decides who wins.
 */
@AbstractBookingAcceptanceIT.PatientDatabase
class Yaw239Sc2AcceptanceIT extends AbstractBookingAcceptanceIT {

    private static final int ROUNDS = 6;
    private static final int DONORS = 30;

    @Test
    void yaw239_sc2_twoDonorsBookingTheLastPlaceAtTheSameTimeOnlyOneSucceedsAndTheOtherSeesSlotFull()
            throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito")); // 4 places per slot
        for (int round = 0; round < ROUNDS; round++) {
            UUID slot = slotId(point, TODAY.plusDays(round), "14:00");
            for (int i = 0; i < 3; i++) {
                bookOk(eligibleDonor(), slot); // three of four places taken: one is left
            }
            String a = eligibleDonor();
            String b = eligibleDonor();

            List<Reply> replies = runTogether(List.of(
                    () -> reply(book(a, slot, key())),
                    () -> reply(book(b, slot, key()))));

            assertThat(replies).as("round %d", round).extracting(Reply::status).containsExactlyInAnyOrder(201, 409);
            assertThat(replies.stream().filter(r -> r.status() == 409).findFirst().orElseThrow().problem())
                    .as("round %d: the loser is told the slot is full", round).isEqualTo("slot-full");
            // No overbooking: 4 places, 4 appointments, nothing more offered.
            assertThat(booked(slot)).as("round %d", round).isEqualTo(4);
            assertThat(bookedAppointments(slot)).as("round %d", round).isEqualTo(4);
            assertThat(freeAccordingToApi(point, slot)).as("round %d", round).isZero();
            // Exactly one of the two donors holds an appointment; the other holds nothing.
            assertThat(mineItems(a).size() + mineItems(b).size()).as("round %d", round).isEqualTo(1);
        }
    }

    @Test
    void yaw239_sc2_thirtyDonorsForThreePlacesExactlyThreeGetThemAndTheRestSeeSlotFull() throws Exception {
        Created point = create(body("FIXED", "Punto pequeno", null, null, daily("14:00", "16:00", 60, 3)));
        UUID slot = slotId(point, TODAY, "14:00");
        UUID neighbour = slotId(point, TODAY, "15:00");
        List<Callable<Reply>> tasks = new ArrayList<>();
        for (int i = 0; i < DONORS; i++) {
            String donor = eligibleDonor();
            tasks.add(() -> reply(book(donor, slot, key())));
        }

        List<Reply> replies = runTogether(tasks);

        assertThat(count(replies, 201)).isEqualTo(3);
        assertThat(count(replies, 409)).isEqualTo(DONORS - 3);
        assertThat(replies.stream().filter(r -> r.status() == 409).map(Reply::problem)).containsOnly("slot-full");
        assertThat(replies.stream().filter(r -> r.status() == 201).map(Reply::location).distinct()).hasSize(3);
        // The three counts the scenario cares about agree: slot.booked, BOOKED appointments, accepted requests.
        assertThat(booked(slot)).isEqualTo(3);
        assertThat(bookedAppointments(slot)).isEqualTo(3);
        assertThat(appointmentRows()).isEqualTo(3);
        assertThat(freeAccordingToApi(point, slot)).isZero();
        assertThat(booked(neighbour)).isZero();
        // Each winner can read the appointment it was given.
        for (Reply winner : replies.stream().filter(r -> r.status() == 201).toList()) {
            assertThat(winner.etag()).isEqualTo("\"0\"");
        }
    }
}
