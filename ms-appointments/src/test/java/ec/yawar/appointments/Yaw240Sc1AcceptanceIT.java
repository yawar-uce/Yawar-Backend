package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * YAW-240 scenario 1 (HU-03): given a donor with an appointment today, when I record the donation, then the appointment
 * is completed and the event is published (outbox) without clinical data.
 */
class Yaw240Sc1AcceptanceIT extends AbstractBookingAcceptanceIT {

    @Test
    void yaw240_sc1_recordingTheDonationCompletesTheAppointmentAndPublishesTheEventWithoutClinicalData()
            throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        String donor = eligibleDonor();
        UUID appointment = appointmentToday(point.id(), donor);
        String staffSubject = "staff-" + UUID.randomUUID();

        var response = intake(appointment, key(), staff(staffSubject))
                .andExpect(status().isCreated())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.appointmentId").value(appointment.toString()))
                .andExpect(jsonPath("$.donorId").value(donorIdOf(donor).toString()))
                .andExpect(jsonPath("$.pointId").value(point.id().toString()))
                .andReturn().getResponse();

        JsonNode body = JSON.readTree(response.getContentAsString());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("donationId", "appointmentId", "donorId", "pointId",
                "donatedAt");

        // The appointment is COMPLETED, its version moved once and the place of the slot stays taken.
        Map<String, Object> row = jdbc.sql("SELECT status, version, slot_id FROM appointment WHERE id = ?")
                .param(appointment).query().singleRow();
        assertThat(row).containsEntry("status", "COMPLETED").containsEntry("version", 1L);
        assertThat(booked((UUID) row.get("slot_id"))).isEqualTo(1);

        // Exactly one donation row, stamped with the database clock; the staff subject stays in the database.
        assertThat(donationRows()).isEqualTo(1);
        Map<String, Object> donation = jdbc.sql("SELECT id, donor_id, point_id, date, recorded_by FROM donation "
                + "WHERE appointment_id = ?").param(appointment).query().singleRow();
        assertThat(donation.get("id").toString()).isEqualTo(body.get("donationId").asString());
        assertThat(donation).containsEntry("recorded_by", staffSubject);
        // Recorded on the date of the appointment (intake refuses any other), whatever "today" is now.
        String appointmentDate = jdbc.sql("SELECT date::text FROM appointment WHERE id = ?").param(appointment)
                .query(String.class).single();
        assertThat(donation.get("date").toString()).isEqualTo(appointmentDate);

        // Exactly one outbox row, with the six fields and nothing else.
        List<Map<String, Object>> events = jdbc.sql("SELECT event_type, routing_key, exchange, aggregate_version, "
                        + "payload::text AS payload FROM outbox WHERE aggregate_id = ? AND event_type = ?")
                .params(appointment.toString(), RECORDED).query().listOfRows();
        assertThat(events).hasSize(1);
        Map<String, Object> event = events.get(0);
        assertThat(event).containsEntry("routing_key", RECORDED).containsEntry("exchange", "yawar.events")
                .containsEntry("aggregate_version", 1L);
        JsonNode payload = JSON.readTree((String) event.get("payload"));
        assertThat(payload.propertyNames()).containsExactlyInAnyOrder("donationId", "appointmentId", "donorId",
                "pointId", "donatedAt", "date");
        assertThat(payload.get("donationId").asString()).isEqualTo(body.get("donationId").asString());
        assertThat(payload.get("appointmentId").asString()).isEqualTo(appointment.toString());
        assertThat(payload.get("donorId").asString()).isEqualTo(body.get("donorId").asString());
        assertThat(payload.get("pointId").asString()).isEqualTo(point.id().toString());
        assertThat(payload.get("donatedAt").asString()).isEqualTo(body.get("donatedAt").asString());
        assertThat(payload.get("date").asString()).isEqualTo(appointmentDate);
        // No staff identity, no Keycloak subject of the donor.
        assertThat(event.get("payload").toString()).doesNotContain(staffSubject).doesNotContain(donor);

        // The donor sees the appointment as COMPLETED.
        getOne(donor, appointment).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
    }
}
