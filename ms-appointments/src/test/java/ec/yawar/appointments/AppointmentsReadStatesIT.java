package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Reading appointments that intake has already closed (COMPLETED, NO_SHOW). Intake (YAW-240) does not exist yet, so the
 * rows are written the way it will leave them: on a slot that started in the past (2020, in the real past for the
 * database clock), with the slot counter still holding their place.
 */
class AppointmentsReadStatesIT extends AbstractBookingAcceptanceIT {

    private static final LocalDate DAY_ONE = LocalDate.of(2020, 1, 6);
    private static final LocalDate DAY_TWO = LocalDate.of(2020, 1, 13);

    private String donor;
    private UUID completed;
    private UUID noShow;
    private UUID completedSlot;
    private UUID noShowSlot;

    @BeforeEach
    void closedAppointments() throws Exception {
        create(fixedBody("Cruz Roja Quito"));
        donor = eligibleDonor();
        completedSlot = pastSlot(DAY_ONE);
        noShowSlot = pastSlot(DAY_TWO);
        completed = insertAppointment(donor, completedSlot, DAY_ONE, "COMPLETED", 3);
        noShow = insertAppointment(donor, noShowSlot, DAY_TWO, "NO_SHOW", 2);
    }

    private UUID pastSlot(LocalDate day) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO slot (id, point_id, starts_at, capacity, booked, version) "
                        + "SELECT ?, id, ?::timestamptz, 4, 1, 0 FROM donation_point")
                .params(id, startsAt(day, "10:00")).update();
        return id;
    }

    private UUID insertAppointment(String userId, UUID slot, LocalDate day, String status, long version) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO appointment (id, donor_id, slot_id, point_id, starts_at, date, status, "
                        + "idempotency_key, version) "
                        + "SELECT ?, e.donor_id, s.id, s.point_id, s.starts_at, ?, ?, ?, ? "
                        + "FROM eligibility e, slot s WHERE e.user_id = ? AND s.id = ?")
                .params(id, day, status, key(), version, userId, slot).update();
        return id;
    }

    @Test
    void aCompletedAppointmentIsReadWithItsStatusAndEtag() throws Exception {
        getOne(donor, completed)
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"3\""))
                .andExpect(jsonPath("$.id").value(completed.toString()))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.slotId").value(completedSlot.toString()))
                .andExpect(jsonPath("$.startsAt").value(startsAt(DAY_ONE, "10:00")))
                .andExpect(jsonPath("$.pointName").value("Cruz Roja Quito"))
                .andExpect(jsonPath("$.cancelReason").doesNotExist())
                .andExpect(jsonPath("$.etag").value("\"3\""));
    }

    @Test
    void aNoShowAppointmentIsReadWithItsStatusAndEtag() throws Exception {
        getOne(donor, noShow)
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"2\""))
                .andExpect(jsonPath("$.id").value(noShow.toString()))
                .andExpect(jsonPath("$.status").value("NO_SHOW"))
                .andExpect(jsonPath("$.slotId").value(noShowSlot.toString()))
                .andExpect(jsonPath("$.startsAt").value(startsAt(DAY_TWO, "10:00")))
                .andExpect(jsonPath("$.cancelReason").doesNotExist());
    }

    @Test
    void theListShowsBothNewestSlotFirstAndAnotherDonorDoesNotSeeThem() throws Exception {
        mine(donor).andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].id").value(noShow.toString()))
                .andExpect(jsonPath("$.items[0].status").value("NO_SHOW"))
                .andExpect(jsonPath("$.items[1].id").value(completed.toString()))
                .andExpect(jsonPath("$.items[1].status").value("COMPLETED"));

        String stranger = eligibleDonor();
        mine(stranger).andExpect(jsonPath("$.items", hasSize(0)));
        expectProblem(getOne(stranger, completed), 404, "appointment-not-found");
        expectProblem(getOne(stranger, noShow), 404, "appointment-not-found");
    }

    @Test
    void aClosedAppointmentCanNeitherBeCancelledNorRescheduledAndStaysAsItWas() throws Exception {
        List<String> before = snapshot();
        UUID target = jdbc.sql("SELECT id FROM slot WHERE starts_at = ?::timestamptz AND id <> ? LIMIT 1")
                .params(startsAt(TODAY, "14:00"), completedSlot).query(UUID.class).single();

        expectProblem(cancel(donor, completed), 409, "appointment-not-bookable-state");
        expectProblem(cancel(donor, noShow), 409, "appointment-not-bookable-state");
        expectProblem(reschedule(donor, completed, target, "\"3\""), 409, "appointment-not-bookable-state");
        expectProblem(reschedule(donor, noShow, target, "\"2\""), 409, "appointment-not-bookable-state");

        assertThat(snapshot()).isEqualTo(before);
        assertThat(booked(target)).isZero();
    }
}
