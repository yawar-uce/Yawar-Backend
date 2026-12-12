package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.DayOfWeek;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * YAW-238 scenario 2 (HU-10): given I have the recruitment role, when I create or edit a point with its schedule and
 * capacity per slot, then it appears in the list; an edit of the capacity shows in the free slots of the list.
 */
class Yaw238Sc2AcceptanceIT extends AbstractAppointmentsIT {

    @Test
    void yaw238_sc2_recruitmentCreatesAPointWithItsScheduleAndCapacityAndItAppearsInTheList() throws Exception {
        var schedules = List.of(
                window(DayOfWeek.MONDAY, "08:00", "12:00", 30, 5),
                window(DayOfWeek.THURSDAY, "14:00", "16:00", 60, 2));

        // Only the recruitment role, no other: the same token a Keycloak realm role would produce.
        var staff = jwt().authorities(new SimpleGrantedAuthority("ROLE_recruitment"));
        var created = mvc.perform(post(POINTS).with(staff).contentType(MediaType.APPLICATION_JSON)
                        .content(json(body("FIXED", "Hospital Metropolitano", null, null, schedules))))
                .andExpect(status().isCreated())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.name").value("Hospital Metropolitano"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn().getResponse();
        String location = created.getHeader("Location");
        assertThat(location).startsWith(POINTS + "/");

        // Its slots were generated in the same transaction: Monday 08:00-12:00 / 30 min (8 of 5 places) and
        // Thursday 14:00-16:00 / 60 min (2 of 2 places), over a 14-day horizon (it starts on a Saturday, so each weekday occurs twice).
        assertThat(slotCount(UUID.fromString(location.substring(location.lastIndexOf('/') + 1)))).isEqualTo(20);

        list(donor())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].name").value("Hospital Metropolitano"))
                .andExpect(jsonPath("$.items[0].schedules", hasSize(2)))
                .andExpect(jsonPath("$.items[0].schedules[?(@.dayOfWeek=='MONDAY')].capacity").value(contains(5)))
                .andExpect(jsonPath("$.items[0].schedules[?(@.dayOfWeek=='MONDAY')].slotMinutes").value(contains(30)))
                .andExpect(jsonPath("$.items[0].schedules[?(@.dayOfWeek=='THURSDAY')].capacity").value(contains(2)))
                .andExpect(jsonPath("$.items[0].freeSlots[?(@.capacity==5)].free").isNotEmpty())
                .andExpect(jsonPath("$.items[0].freeSlots[?(@.capacity==2)].free").isNotEmpty());
    }

    @Test
    void yaw238_sc2_recruitmentEditsTheCapacityPerSlotAndTheListShowsTheNewCapacityInTheFreeSlots() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        list(donor())
                .andExpect(jsonPath("$.items[0].freeSlots", hasSize(14)))
                .andExpect(jsonPath("$.items[0].freeSlots[*].capacity", everyItem(is(4))));

        // Edit: capacity 4 -> 6 and a new name, with the ETag read at creation.
        Map<String, Object> edited = fixedBody("Cruz Roja Quito Norte");
        edited.put("schedules", daily("14:00", "16:00", 60, 6));
        putAsStaff(point, edit(edited, null))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.name").value("Cruz Roja Quito Norte"));

        list(donor())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(point.id().toString()))
                .andExpect(jsonPath("$.items[0].name").value("Cruz Roja Quito Norte"))
                .andExpect(jsonPath("$.items[0].schedules[0].capacity").value(6))
                .andExpect(jsonPath("$.items[0].freeSlots", hasSize(14)))
                .andExpect(jsonPath("$.items[0].freeSlots[*].capacity", everyItem(is(6))))
                .andExpect(jsonPath("$.items[0].freeSlots[*].free", everyItem(is(6))));
    }

    @Test
    void yaw238_sc2_recruitmentEditsTheScheduleAndTheListOffersTheNewHoursOnly() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));

        Map<String, Object> edited = fixedBody("Cruz Roja Quito");
        edited.put("schedules", daily("15:00", "16:00", 60, 4)); // the 14:00 slot is gone
        putAsStaff(point, edit(edited, null)).andExpect(status().isOk());

        list(donor())
                .andExpect(jsonPath("$.items[0].freeSlots", hasSize(7)))
                .andExpect(jsonPath("$.items[0].freeSlots[0].startsAt").value(startsAt(TODAY, "15:00")))
                .andExpect(jsonPath("$.items[0].freeSlots[*].startsAt", everyItem(org.hamcrest.Matchers.endsWith("T20:00:00Z"))));
        assertThat(slotCount(point.id())).isEqualTo(14);
    }

}
