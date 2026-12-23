package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * YAW-239 scenario 1 (HU-03): given a slot with free capacity, when I book it, then I get the appointment and the free
 * capacity of the slot decreases.
 */
class Yaw239Sc1AcceptanceIT extends AbstractBookingAcceptanceIT {

    @Test
    void yaw239_sc1_bookingASlotWithFreeCapacityReturnsTheAppointmentAndTakesOnePlace() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        JsonNode first = freeSlotsOf(point).get(0);
        UUID slot = UUID.fromString(first.get("id").asString());
        // The donor sees 4 free places of 4 before booking.
        assertThat(first.get("capacity").asInt()).isEqualTo(4);
        assertThat(first.get("free").asInt()).isEqualTo(4);
        String donor = eligibleDonor();

        var response = book(donor, slot, key())
                .andExpect(status().isCreated())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.status").value("BOOKED"))
                .andExpect(jsonPath("$.slotId").value(slot.toString()))
                .andExpect(jsonPath("$.pointId").value(point.id().toString()))
                .andExpect(jsonPath("$.pointName").value("Cruz Roja Quito"))
                .andExpect(jsonPath("$.pointAddress").value("Av. Colombia y Elia Liut"))
                .andExpect(jsonPath("$.startsAt").value(first.get("startsAt").asString()))
                .andExpect(jsonPath("$.etag").value("\"0\""))
                .andExpect(jsonPath("$.cancelReason").doesNotExist())
                .andReturn().getResponse();

        UUID id = UUID.fromString(JSON.readTree(response.getContentAsString()).get("id").asString());
        assertThat(response.getHeader("Location")).endsWith(APPOINTMENTS + "/" + id);
        // The Location is the appointment: following it gives the same body and ETag.
        getOne(donor, id).andExpect(status().isOk()).andExpect(header().string("ETag", "\"0\""))
                .andExpect(content().json(response.getContentAsString()));
        mine(donor).andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.items[0].id").value(id.toString()));

        // The free capacity decreased: in the slot row, in the point of the donor-facing API and in its list.
        assertThat(booked(slot)).isEqualTo(1);
        assertThat(bookedAppointments(slot)).isEqualTo(1);
        assertThat(freeAccordingToApi(point, slot)).isEqualTo(3);
        list(donor())
                .andExpect(jsonPath("$.items[0].freeSlots[0].id").value(slot.toString()))
                .andExpect(jsonPath("$.items[0].freeSlots[0].capacity").value(4))
                .andExpect(jsonPath("$.items[0].freeSlots[0].free").value(3));
    }

    @Test
    void yaw239_sc1_everyBookingTakesExactlyOnePlaceAndAFullSlotDisappearsFromTheFreeSlots() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID slot = slotId(point, TODAY, "14:00");
        UUID other = slotId(point, TODAY, "15:00");

        for (int taken = 1; taken <= 4; taken++) {
            bookOk(eligibleDonor(), slot);
            assertThat(booked(slot)).isEqualTo(taken);
            assertThat(freeAccordingToApi(point, slot)).isEqualTo(4 - taken);
        }

        // Full: no longer offered, and the next donor is refused without touching any counter.
        assertThat(freeSlotsOf(point).valueStream().map(n -> n.get("id").asString())).doesNotContain(slot.toString());
        expectProblem(book(eligibleDonor(), slot, key()), 409, "slot-full");
        assertThat(booked(slot)).isEqualTo(4);
        // The neighbouring slot of the same point is not affected by any of it.
        assertThat(booked(other)).isZero();
        assertThat(freeAccordingToApi(point, other)).isEqualTo(4);
    }
}
