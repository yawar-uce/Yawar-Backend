package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;

/**
 * YAW-238 scenario 3: given a point is closed, when donors browse, then it is not offered for new appointments
 * (not in the list, not reachable by id, and it has no free slots left to book).
 */
class Yaw238Sc3AcceptanceIT extends AbstractAppointmentsIT {

    @Test
    void yaw238_sc3_aClosedPointIsNotOfferedToDonorsWhileTheOthersStillAre() throws Exception {
        Created closing = create(fixedBody("Cruz Roja Quito"));
        Created staying = create(fixedBody("Hospital Metropolitano"));
        assertThat(slotCount(closing.id())).isPositive();

        putAsStaff(closing, edit(fixedBody("Cruz Roja Quito"), "CLOSED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.freeSlots", empty()));

        // The list offers the open point only.
        list(donor())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains(staying.id().toString())))
                .andExpect(jsonPath("$.items[0].freeSlots").isNotEmpty());
        // A donor cannot reach it by id either, so no slot of it can be chosen.
        one(closing.id(), donor()).andExpect(status().isNotFound());
        // Nothing bookable is left in the database for it (YAW-239 books against slot rows).
        assertThat(slotCount(closing.id())).isZero();
    }

    @Test
    void yaw238_sc3_aClosedPointStaysVisibleToStaffButWithoutFreeSlots() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        putAsStaff(point, edit(fixedBody("Cruz Roja Quito"), "CLOSED")).andExpect(status().isOk());

        one(point.id(), recruitment())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.freeSlots", empty()));
        list(donor()).andExpect(jsonPath("$.items", empty()));
    }
}
