package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * YAW-239 scenario 4 (HU-03): given I have an appointment, when I reschedule it, then the old slot is freed, the new one
 * is taken and I get a confirmation; when I cancel it, the slot is freed.
 */
class Yaw239Sc4AcceptanceIT extends AbstractBookingAcceptanceIT {

    private Created point;
    private UUID today14;
    private UUID tomorrow14;

    @BeforeEach
    void aPointWithSlots() throws Exception {
        point = create(fixedBody("Cruz Roja Quito"));
        today14 = slotId(point, TODAY, "14:00");
        tomorrow14 = slotId(point, TODAY.plusDays(1), "14:00");
    }

    @Test
    void yaw239_sc4_reschedulingFreesTheOldSlotTakesTheNewOneAndConfirmsWithTheSameAppointment() throws Exception {
        String donor = eligibleDonor();
        UUID id = bookOk(donor, today14);
        assertThat(freeAccordingToApi(point, today14)).isEqualTo(3);
        assertThat(freeAccordingToApi(point, tomorrow14)).isEqualTo(4);

        reschedule(donor, id, tomorrow14, "\"0\"")
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.slotId").value(tomorrow14.toString()))
                .andExpect(jsonPath("$.startsAt").value(startsAt(TODAY.plusDays(1), "14:00")))
                .andExpect(jsonPath("$.status").value("BOOKED"))
                .andExpect(jsonPath("$.etag").value("\"1\""));

        assertThat(booked(today14)).isZero();
        assertThat(booked(tomorrow14)).isEqualTo(1);
        assertThat(freeAccordingToApi(point, today14)).isEqualTo(4);
        assertThat(freeAccordingToApi(point, tomorrow14)).isEqualTo(3);
        // It is still the one appointment of the donor: no second row, no second place.
        assertThat(appointmentRows()).isEqualTo(1);
        // The ETag of the old version no longer matches.
        expectProblem(reschedule(donor, id, today14, "\"0\""), 412, "stale-appointment");
        assertThat(booked(today14)).isZero();
    }

    @Test
    void yaw239_sc4_cancellingFreesThePlaceAnswers204AndMyAppointmentsShowTheCancellation() throws Exception {
        String donor = eligibleDonor();
        String other = eligibleDonor();
        UUID id = bookOk(donor, today14);
        bookOk(other, today14); // someone else keeps a place: booked is 2 and must go to 1
        assertThat(freeAccordingToApi(point, today14)).isEqualTo(2);

        cancel(donor, id).andExpect(status().isNoContent()).andExpect(content().string(""));

        assertThat(booked(today14)).isEqualTo(1);
        assertThat(freeAccordingToApi(point, today14)).isEqualTo(3);
        getOne(donor, id).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReason").value("DONOR"))
                .andExpect(jsonPath("$.etag").value("\"1\""));
        mine(donor).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].status").value("CANCELLED"));
        // Cancelling again changes nothing: the place is given back once, the other donor keeps theirs.
        cancel(donor, id).andExpect(status().isNoContent());
        assertThat(booked(today14)).isEqualTo(1);
        assertThat(mineItems(other)).hasSize(1);
    }

    @Test
    void yaw239_sc4_bookRescheduleAndCancelInARowLeavesMyAppointmentsInTheFinalState() throws Exception {
        String donor = eligibleDonor();
        UUID dayAfter = slotId(point, TODAY.plusDays(2), "15:00");
        UUID id = idOf(book(donor, today14, key()).andExpect(status().isCreated()));

        // Each confirmation carries the ETag for the next change.
        String etag = reschedule(donor, id, tomorrow14, "\"0\"").andExpect(status().isOk()).andReturn().getResponse()
                .getHeader("ETag");
        assertThat(etag).isEqualTo("\"1\"");
        reschedule(donor, id, dayAfter, etag).andExpect(status().isOk()).andExpect(header().string("ETag", "\"2\""));
        assertThat(booked(today14) + booked(tomorrow14)).isZero();
        assertThat(booked(dayAfter)).isEqualTo(1);
        mine(donor).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].slotId").value(dayAfter.toString()))
                .andExpect(jsonPath("$.items[0].status").value("BOOKED"))
                .andExpect(jsonPath("$.items[0].etag").value("\"2\""));

        cancel(donor, id).andExpect(status().isNoContent());

        // Final state: cancelled, nothing held anywhere, and the donor is free to book again.
        assertThat(jdbc.sql("SELECT sum(booked) FROM slot").query(Long.class).single()).isZero();
        mine(donor).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(id.toString()))
                .andExpect(jsonPath("$.items[0].status").value("CANCELLED"))
                .andExpect(jsonPath("$.items[0].cancelReason").value("DONOR"))
                .andExpect(jsonPath("$.items[0].etag").value("\"3\""));
        bookOk(donor, today14);
        assertThat(booked(today14)).isEqualTo(1);
        mine(donor).andExpect(jsonPath("$.items", hasSize(2)));
    }
}
