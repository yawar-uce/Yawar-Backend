package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * YAW-238 scenario 1 (HU-06): given fixed and temporary points, when I open the list, then I see name, address, type,
 * schedule and the free slots of the next days; temporary points only while active (ADR-048: listed from creation
 * until the end of the validity window; an expired or closed one is not listed).
 */
class Yaw238Sc1AcceptanceIT extends AbstractAppointmentsIT {

    @Test
    void yaw238_sc1_listShowsFixedAndActiveTemporaryPointsWithScheduleAndFreeSlotsOfTheNextDays() throws Exception {
        // Over since yesterday: not offered. A drive that already ended cannot be created, so it is created four
        // days earlier, when it was still running, and the clock then moves to the day of the scenario.
        moveClockTo(NOW.minus(Duration.ofDays(4)));
        create(driveBody("Jornada pasada", TODAY.minusDays(5), TODAY.minusDays(1)));
        moveClockTo(NOW);
        create(fixedBody("Cruz Roja Quito"));
        // Running now: yesterday .. in two days.
        create(driveBody("Campus UCE", TODAY.minusDays(1), TODAY.plusDays(2)));
        // Announced: starts in three days; bookable in advance (ADR-048), slots only inside its window.
        create(driveBody("Feria del Sur", TODAY.plusDays(3), TODAY.plusDays(4)));

        list(donor())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].name").value(contains("Campus UCE", "Cruz Roja Quito", "Feria del Sur")))
                .andExpect(jsonPath("$.hasNext").value(false))
                // Fixed point: name, address, type, schedule and 7 days x 2 free slots. The slots of today before
                // 10:00 local (the clock) would be skipped; both of today are at 14:00 and 15:00, so all remain.
                .andExpect(jsonPath("$.items[1].type").value("FIXED"))
                .andExpect(jsonPath("$.items[1].address").value("Av. Colombia y Elia Liut"))
                .andExpect(jsonPath("$.items[1].validFrom").value(nullValue()))
                .andExpect(jsonPath("$.items[1].validTo").value(nullValue()))
                .andExpect(jsonPath("$.items[1].status").value("ACTIVE"))
                .andExpect(jsonPath("$.items[1].schedules", hasSize(7)))
                .andExpect(jsonPath("$.items[1].schedules[0].opens").value("14:00:00"))
                .andExpect(jsonPath("$.items[1].schedules[0].closes").value("16:00:00"))
                .andExpect(jsonPath("$.items[1].schedules[0].slotMinutes").value(60))
                .andExpect(jsonPath("$.items[1].schedules[0].capacity").value(4))
                .andExpect(jsonPath("$.items[1].freeSlots", hasSize(14)))
                .andExpect(jsonPath("$.items[1].freeSlots[0].startsAt").value(startsAt(TODAY, "14:00")))
                .andExpect(jsonPath("$.items[1].freeSlots[0].capacity").value(4))
                .andExpect(jsonPath("$.items[1].freeSlots[0].free").value(4))
                .andExpect(jsonPath("$.items[1].freeSlots[13].startsAt").value(startsAt(TODAY.plusDays(6), "15:00")))
                // Running drive: distinguished by its type and its dates; slots from today to the end of the window.
                .andExpect(jsonPath("$.items[0].type").value("TEMPORARY"))
                .andExpect(jsonPath("$.items[0].validFrom").value(TODAY.minusDays(1).toString()))
                .andExpect(jsonPath("$.items[0].validTo").value(TODAY.plusDays(2).toString()))
                .andExpect(jsonPath("$.items[0].freeSlots", hasSize(6)))
                .andExpect(jsonPath("$.items[0].freeSlots[0].startsAt").value(startsAt(TODAY, "14:00")))
                .andExpect(jsonPath("$.items[0].freeSlots[5].startsAt").value(startsAt(TODAY.plusDays(2), "15:00")))
                // Announced drive: listed, with slots only from its first day.
                .andExpect(jsonPath("$.items[2].type").value("TEMPORARY"))
                .andExpect(jsonPath("$.items[2].freeSlots", hasSize(4)))
                .andExpect(jsonPath("$.items[2].freeSlots[0].startsAt").value(startsAt(TODAY.plusDays(3), "14:00")))
                .andExpect(jsonPath("$.items[2].freeSlots[3].startsAt").value(startsAt(TODAY.plusDays(4), "15:00")));
    }

    @Test
    void yaw238_sc1_aFullSlotIsNotListedAsFreeAndSlotsBeyondTheNextSevenDaysAreNotShown() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        jdbc.sql("UPDATE slot SET booked = capacity WHERE point_id = ? AND starts_at = ?::timestamptz")
                .params(point.id(), startsAt(TODAY, "14:00")).update();

        list(donor())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].freeSlots", hasSize(13)))
                .andExpect(jsonPath("$.items[0].freeSlots[0].startsAt").value(startsAt(TODAY, "15:00")))
                // 14 days of slots are generated, the list shows the next 7 (today included) and no later one.
                .andExpect(jsonPath("$.items[0].freeSlots[12].startsAt").value(startsAt(TODAY.plusDays(6), "15:00")));
        assertThat(slotCount(point.id())).isEqualTo(28);
    }
}
