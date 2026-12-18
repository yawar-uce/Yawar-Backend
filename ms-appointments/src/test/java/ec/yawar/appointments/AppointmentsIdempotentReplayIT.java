package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Idempotency-Key over HTTP (C-08): a repeated POST, sequential or parallel, gives the same appointment and takes ONE
 * place. The point has 30 places per slot so that a leaked place would show as a counter that is too high, not as a
 * full slot.
 */
@AbstractBookingAcceptanceIT.PatientDatabase
class AppointmentsIdempotentReplayIT extends AbstractBookingAcceptanceIT {

    private Created point;
    private UUID today14;
    private UUID today15;

    @BeforeEach
    void aPointWithBigSlots() throws Exception {
        point = create(body("FIXED", "Cruz Roja Quito", null, null, daily("14:00", "16:00", 60, 30)));
        today14 = slotId(point, TODAY, "14:00");
        today15 = slotId(point, TODAY, "15:00");
    }

    @Test
    void repeatingTheSameKeyAndSlotReturnsTheSameAppointmentAndTakesOnePlace() throws Exception {
        String donor = eligibleDonor();
        String key = key();
        Reply first = reply(book(donor, today14, key));

        for (int repeat = 0; repeat < 3; repeat++) {
            Reply again = reply(book(donor, today14, key));
            assertThat(again.status()).isEqualTo(201);
            assertThat(again.body()).isEqualTo(first.body());
            assertThat(again.location()).isEqualTo(first.location());
            assertThat(again.etag()).isEqualTo(first.etag());
        }

        assertThat(first.status()).isEqualTo(201);
        assertThat(booked(today14)).isEqualTo(1);
        assertThat(freeAccordingToApi(point, today14)).isEqualTo(29);
        assertThat(appointmentRows()).isEqualTo(1);
        assertThat(mineItems(donor)).hasSize(1);
    }

    @Test
    void tenParallelRepeatsOfTheSameRequestAllGetTheSameAppointmentAndTakeOnePlace() throws Exception {
        String donor = eligibleDonor();
        String key = key();
        List<Callable<Reply>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> reply(book(donor, today14, key)));
        }

        List<Reply> replies = runTogether(tasks);

        assertThat(replies).extracting(Reply::status).containsOnly(201);
        assertThat(replies.stream().map(Reply::appointmentId).distinct()).hasSize(1);
        assertThat(replies.stream().map(Reply::location).distinct()).hasSize(1);
        assertThat(booked(today14)).isEqualTo(1);
        assertThat(bookedAppointments(today14)).isEqualTo(1);
        assertThat(appointmentRows()).isEqualTo(1);
    }

    // The repeats wait for the first request on the idempotency lock, not on the slot row: none of them may find the
    // slot full once the first request has taken its last place.
    @Test
    void tenParallelRepeatsForTheLastPlaceAllGetTheSameAppointmentWith201() throws Exception {
        Created scarce = create(body("FIXED", "Cruz Roja Cuenca", null, null, daily("14:00", "16:00", 60, 1)));
        for (String start : List.of("14:00", "15:00")) {
            UUID lastPlace = slotId(scarce, TODAY, start);
            String donor = eligibleDonor();
            String key = key();
            List<Callable<Reply>> tasks = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                tasks.add(() -> reply(book(donor, lastPlace, key)));
            }

            List<Reply> replies = runTogether(tasks);

            assertThat(replies).as(start).extracting(Reply::status).containsOnly(201);
            assertThat(replies.stream().map(Reply::appointmentId).distinct()).as(start).hasSize(1);
            assertThat(booked(lastPlace)).as(start).isEqualTo(1);
            assertThat(bookedAppointments(lastPlace)).as(start).isEqualTo(1);
        }
    }

    @Test
    void theSameKeyForTwoSlotsInParallelGivesOneAppointmentRefusesTheOtherAndLeaksNoPlace() throws Exception {
        int rounds = 5;
        for (int round = 0; round < rounds; round++) {
            String donor = eligibleDonor();
            String key = key();

            List<Reply> replies = runTogether(List.of(
                    () -> reply(book(donor, today14, key)),
                    () -> reply(book(donor, today15, key))));

            assertThat(replies).as("round %d", round).extracting(Reply::status).containsExactlyInAnyOrder(201, 422);
            assertThat(replies.stream().filter(r -> r.status() == 422).findFirst().orElseThrow().problem())
                    .isEqualTo("idempotency-key-reused");
        }

        // One place per round was kept; the place the refused attempt had taken was given back every time.
        assertThat(booked(today14) + booked(today15)).isEqualTo(rounds);
        assertThat(appointmentRows()).isEqualTo(rounds);
    }

    @Test
    void theSameKeyOfTwoDonorsIsNotTheSameRequest() throws Exception {
        String key = key();
        String a = eligibleDonor();
        String b = eligibleDonor();

        UUID idA = idOf(book(a, today14, key).andExpect(status().isCreated()));
        UUID idB = idOf(book(b, today14, key).andExpect(status().isCreated()));

        assertThat(idA).isNotEqualTo(idB);
        assertThat(booked(today14)).isEqualTo(2);
        assertThat(mineItems(a)).hasSize(1);
        assertThat(mineItems(b)).hasSize(1);
    }
}
