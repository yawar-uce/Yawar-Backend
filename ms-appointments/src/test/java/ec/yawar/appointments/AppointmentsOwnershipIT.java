package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Resource ownership over HTTP (T01): donor B never sees or changes donor A's appointment. Every operation answers
 * 404, the same as for an appointment that does not exist, and no slot counter or appointment row changes.
 */
class AppointmentsOwnershipIT extends AbstractBookingAcceptanceIT {

    private Created point;
    private UUID today14;
    private UUID tomorrow14;
    private String owner;
    private String stranger;
    private UUID id;

    @BeforeEach
    void ownerHoldsAnAppointment() throws Exception {
        point = create(fixedBody("Cruz Roja Quito"));
        today14 = slotId(point, TODAY, "14:00");
        tomorrow14 = slotId(point, TODAY.plusDays(1), "14:00");
        owner = eligibleDonor();
        stranger = eligibleDonor();
        id = bookOk(owner, today14);
    }

    @Test
    void anotherDonorCannotReadTheAppointmentNorFindItInTheirList() throws Exception {
        expectProblem(getOne(stranger, id), 404, "appointment-not-found");
        mine(stranger).andExpect(jsonPath("$.items", hasSize(0)));
        // The owner still sees it, untouched.
        getOne(owner, id).andExpect(status().isOk()).andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.status").value("BOOKED"));
    }

    @Test
    void anotherDonorCannotCancelItAndNothingChanges() throws Exception {
        List<String> before = snapshot();

        expectProblem(cancel(stranger, id), 404, "appointment-not-found");

        assertThat(snapshot()).isEqualTo(before);
        assertThat(booked(today14)).isEqualTo(1);
        getOne(owner, id).andExpect(jsonPath("$.status").value("BOOKED"));
    }

    @Test
    void anotherDonorCannotMoveItEvenWithTheRightEtagAndNothingChanges() throws Exception {
        List<String> before = snapshot();

        expectProblem(reschedule(stranger, id, tomorrow14, "\"0\""), 404, "appointment-not-found");

        assertThat(snapshot()).isEqualTo(before);
        assertThat(booked(today14)).isEqualTo(1);
        assertThat(booked(tomorrow14)).isZero();
        getOne(owner, id).andExpect(jsonPath("$.slotId").value(today14.toString()));
    }

    @Test
    void aCallerWithoutAProfileCannotReadCancelOrMoveItEither() throws Exception {
        String unknown = UUID.randomUUID().toString();
        List<String> before = snapshot();

        expectProblem(getOne(unknown, id), 404, "appointment-not-found");
        expectProblem(cancel(unknown, id), 404, "appointment-not-found");
        expectProblem(reschedule(unknown, id, tomorrow14, "\"0\""), 404, "appointment-not-found");

        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void anotherDonorUsingTheOwnersIdempotencyKeyGetsTheirOwnAppointmentNotTheOwners() throws Exception {
        String key = key();
        UUID ownersAppointment = idOf(book(eligibleDonor(), tomorrow14, key).andExpect(status().isCreated()));

        UUID strangersAppointment = idOf(book(stranger, today14, key).andExpect(status().isCreated()));

        assertThat(strangersAppointment).isNotEqualTo(ownersAppointment);
        mine(stranger).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(strangersAppointment.toString()))
                .andExpect(jsonPath("$.items[0].slotId").value(today14.toString()));
        assertThat(booked(tomorrow14)).isEqualTo(1);
        assertThat(booked(today14)).isEqualTo(2);
    }
}
