package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/** The units API through the whole stack: list with filters and paging, detail, release and the state change. */
class UnitsApiIT extends AbstractInventoryIT {

    private static final String UNITS = "/api/v1/units";
    private static final UUID QUITO = UUID.randomUUID();
    private static final UUID CUENCA = UUID.randomUUID();

    private UUID quarantined() {
        return unit(UnitStatus.QUARANTINE, null, Component.WHOLE_BLOOD, QUITO, NOW.plus(Duration.ofDays(30)), null);
    }

    private ResultActions write(MockHttpServletRequestBuilder request, String ifMatch, Map<String, Object> body)
            throws Exception {
        request.with(logistics()).contentType(MediaType.APPLICATION_JSON).content(json(body));
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return mvc.perform(request);
    }

    private ResultActions release(UUID id, String ifMatch, Map<String, Object> body) throws Exception {
        return write(post(UNITS + "/" + id + "/release"), ifMatch, body);
    }

    private ResultActions changeState(UUID id, String ifMatch, Map<String, Object> body) throws Exception {
        return write(patch(UNITS + "/" + id + "/state"), ifMatch, body);
    }

    private static Map<String, Object> body(Object... keysAndValues) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            m.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return m;
    }

    // --- detail -------------------------------------------------------------------------------------------------

    @Test
    void aUnitIsReturnedWithItsETagAndWithoutTheDonor() throws Exception {
        UUID fridge = UUID.randomUUID();
        UUID id = unit(UnitStatus.AVAILABLE, BloodType.O_NEG, Component.RBC, QUITO, NOW.plus(Duration.ofDays(3)),
                fridge);

        String response = mvc.perform(get(UNITS + "/" + id).with(auditor()))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.bankId").value(QUITO.toString()))
                .andExpect(jsonPath("$.bloodType").value("O_NEG"))
                .andExpect(jsonPath("$.component").value("RBC"))
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.expiresAt").value(NOW.plus(Duration.ofDays(3)).toString()))
                .andExpect(jsonPath("$.expired").value(false))
                .andExpect(jsonPath("$.fridgeId").value(fridge.toString()))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.donationId").exists())
                .andExpect(jsonPath("$.donorId").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String donor = jdbc.sql("SELECT donor_id::text FROM blood_unit WHERE id = ?").param(id).query(String.class)
                .single();
        assertThat(response).doesNotContain(donor);
    }

    @Test
    void anUnknownUnitIs404AndAMalformedIdIs400() throws Exception {
        expectProblem(mvc.perform(get(UNITS + "/" + UUID.randomUUID()).with(logistics())), 404, "unit-not-found");
        expectProblem(mvc.perform(get(UNITS + "/not-a-uuid").with(logistics())), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", contains("id")));
    }

    // --- list ---------------------------------------------------------------------------------------------------

    @Test
    void theListIsOrderedByExpiryAndPaged() throws Exception {
        UUID in9 = available(BloodType.O_POS, Component.RBC, QUITO, 9);
        UUID in1 = available(BloodType.O_POS, Component.RBC, QUITO, 1);
        UUID in5 = available(BloodType.A_POS, Component.PLASMA, CUENCA, 5);

        mvc.perform(get(UNITS).with(logistics()).param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].id").value(in1.toString()))
                .andExpect(jsonPath("$.items[1].id").value(in5.toString()))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.totalPages").value(2));
        mvc.perform(get(UNITS).with(logistics()).param("size", "2").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(in9.toString()));
    }

    @Test
    void theFiltersCombine() throws Exception {
        UUID wanted = available(BloodType.O_POS, Component.RBC, QUITO, 2);
        available(BloodType.O_POS, Component.RBC, CUENCA, 2);
        available(BloodType.O_POS, Component.PLASMA, QUITO, 2);
        available(BloodType.A_POS, Component.RBC, QUITO, 2);
        unit(UnitStatus.QUARANTINE, BloodType.O_POS, Component.RBC, QUITO, NOW.plus(Duration.ofDays(2)), null);

        mvc.perform(get(UNITS).with(administrator()).param("bloodType", "O_POS").param("component", "RBC")
                        .param("status", "AVAILABLE").param("bankId", QUITO.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].id").value(wanted.toString()));
        mvc.perform(get(UNITS).with(administrator()).param("status", "QUARANTINE"))
                .andExpect(jsonPath("$.totalItems").value(1));
    }

    @Test
    void expiringWithinDaysKeepsTheUnitsAboutToExpireThatAreStillInTheBank() throws Exception {
        UUID soon = available(BloodType.O_POS, Component.PLATELETS, QUITO, 2);
        UUID alreadyExpired = unit(UnitStatus.AVAILABLE, BloodType.O_POS, Component.PLATELETS, QUITO,
                NOW.minusSeconds(5), null);
        available(BloodType.O_POS, Component.PLATELETS, QUITO, 10);
        unit(UnitStatus.DISCARDED, BloodType.O_POS, Component.PLATELETS, QUITO, NOW.plus(Duration.ofDays(1)), null);

        mvc.perform(get(UNITS).with(logistics()).param("expiringWithinDays", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[0].id").value(alreadyExpired.toString()))
                .andExpect(jsonPath("$.items[0].expired").value(true))
                .andExpect(jsonPath("$.items[1].id").value(soon.toString()));
    }

    @Test
    void aMalformedFilterOrPageIs400AndNamesTheParameter() throws Exception {
        expectProblem(mvc.perform(get(UNITS).with(logistics()).param("status", "LOST")), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", contains("status")));
        expectProblem(mvc.perform(get(UNITS).with(logistics()).param("bloodType", "O+")), 400, "invalid-request");
        expectProblem(mvc.perform(get(UNITS).with(logistics()).param("size", "51")), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", contains("size")));
        expectProblem(mvc.perform(get(UNITS).with(logistics()).param("page", "-1")), 400, "invalid-request");
        expectProblem(mvc.perform(get(UNITS).with(logistics()).param("expiringWithinDays", "366")), 400,
                "invalid-request");
    }

    // --- release ------------------------------------------------------------------------------------------------

    @Test
    void releasingAUnitConfirmsItsBloodTypeMakesItAvailableAndPublishesIt() throws Exception {
        UUID id = quarantined();
        UUID fridge = UUID.randomUUID();

        release(id, "\"0\"", body("bloodType", "B_NEG", "fridgeId", fridge.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.bloodType").value("B_NEG"))
                .andExpect(jsonPath("$.fridgeId").value(fridge.toString()))
                .andExpect(jsonPath("$.version").value(1));

        assertThat(unitRow(id)).containsEntry("status", "AVAILABLE").containsEntry("blood_type", "B_NEG");
        JsonNode event = outbox("inventory.unit.available").getFirst();
        assertThat(event.get("unitId").asString()).isEqualTo(id.toString());
        assertThat(event.get("bloodType").asString()).isEqualTo("B_NEG");
        assertThat(event.has("donorId")).isFalse();
    }

    @Test
    void aReleaseWithoutIfMatchIs428AndWithAnOldOrUnreadableOneIs412() throws Exception {
        UUID id = quarantined();
        Map<String, Object> body = body("bloodType", "B_NEG");

        expectProblem(release(id, null, body), 428, "if-match-required");
        expectProblem(release(id, "\"7\"", body), 412, "stale-unit");
        expectProblem(release(id, "*", body), 412, "stale-unit");
        expectProblem(release(id, "W/\"0\"", body), 412, "stale-unit");

        assertThat(unitRow(id)).containsEntry("status", "QUARANTINE").containsEntry("version", 0L);
        assertThat(outboxCount("inventory.unit.available")).isZero();
    }

    @Test
    void aReleaseNeedsABloodTypeAndAUnitThatHasNotExpired() throws Exception {
        UUID untyped = quarantined();
        UUID expired = unit(UnitStatus.QUARANTINE, null, Component.PLATELETS, QUITO, NOW.minusSeconds(1), null);

        expectProblem(release(untyped, "\"0\"", body()), 422, "blood-type-required");
        expectProblem(release(expired, "\"0\"", body("bloodType", "O_POS")), 422, "unit-expired");
        expectProblem(release(untyped, "\"0\"", body("bloodType", "O+")), 400, "invalid-request");
    }

    @Test
    void releasingAUnitThatIsNotInQuarantineIsAnInvalidTransition() throws Exception {
        UUID id = available(BloodType.O_POS, Component.RBC, QUITO, 3);

        expectProblem(release(id, "\"0\"", body()), 409, "invalid-unit-transition")
                .andExpect(jsonPath("$.from").value("AVAILABLE"))
                .andExpect(jsonPath("$.to").value("AVAILABLE"));
        expectProblem(release(UUID.randomUUID(), "\"0\"", body("bloodType", "O_POS")), 404, "unit-not-found");
    }

    // --- state change -------------------------------------------------------------------------------------------

    @Test
    void discardingAUnitNeedsAReasonAndStoresItWithTheNote() throws Exception {
        UUID id = available(BloodType.O_POS, Component.RBC, QUITO, 3);

        expectProblem(changeState(id, "\"0\"", body("status", "DISCARDED")), 422, "discard-reason-required");
        expectProblem(changeState(id, "\"0\"", body("status", "DISCARDED", "reason", "EXPIRED")), 422,
                "discard-reason-required");
        assertThat(unitStatus(id)).isEqualTo("AVAILABLE");

        changeState(id, "\"0\"", body("status", "DISCARDED", "reason", "DAMAGED", "note", "Bag torn in transport"))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.status").value("DISCARDED"))
                .andExpect(jsonPath("$.discardReason").value("DAMAGED"))
                .andExpect(jsonPath("$.discardNote").value("Bag torn in transport"));

        JsonNode event = outbox("inventory.unit.discarded").getFirst();
        assertThat(event.get("reason").asString()).isEqualTo("DAMAGED");
        // The free-text note stays in the service: it is not part of the event.
        assertThat(event.toString()).doesNotContain("Bag torn");
        // A discarded unit is final.
        expectProblem(changeState(id, "\"1\"", body("status", "QUARANTINE")), 409, "invalid-unit-transition")
                .andExpect(jsonPath("$.from").value("DISCARDED")).andExpect(jsonPath("$.to").value("QUARANTINE"));
    }

    @Test
    void staffCanSendAnAvailableUnitBackToQuarantine() throws Exception {
        UUID id = available(BloodType.O_POS, Component.RBC, QUITO, 3);

        changeState(id, "\"0\"", body("status", "QUARANTINE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUARANTINE"))
                .andExpect(jsonPath("$.bloodType").value("O_POS"));

        assertThat(outbox("inventory.unit.blocked").getFirst().get("cause").asString()).isEqualTo("MANUAL");
    }

    @Test
    void onlyQuarantineAndDiscardedCanBeSetAndTheBodyIsValidated() throws Exception {
        UUID id = quarantined();

        for (String status : new String[] {"AVAILABLE", "RESERVED", "IN_TRANSIT", "DELIVERED"}) {
            expectProblem(changeState(id, "\"0\"", body("status", status)), 422, "state-not-settable");
        }
        expectProblem(changeState(id, "\"0\"", body()), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", contains("status")));
        expectProblem(changeState(id, "\"0\"", body("status", "LOST")), 400, "invalid-request");
        expectProblem(changeState(id, "\"0\"", body("status", "DISCARDED", "reason", "DAMAGED", "note",
                "x".repeat(201))), 400, "invalid-request").andExpect(jsonPath("$.fields", contains("note")));
        expectProblem(changeState(id, null, body("status", "DISCARDED", "reason", "DAMAGED")), 428,
                "if-match-required");
        expectProblem(changeState(id, "\"3\"", body("status", "DISCARDED", "reason", "DAMAGED")), 412,
                "stale-unit");
        assertThat(unitRow(id)).containsEntry("status", "QUARANTINE").containsEntry("version", 0L);
    }

    @Test
    void discardingAReservedUnitReleasesItsReservation() throws Exception {
        UUID id = unit(UnitStatus.RESERVED, BloodType.O_POS, Component.RBC, QUITO, NOW.plus(Duration.ofDays(3)),
                null);
        UUID reservation = (UUID) unitRow(id).get("reservation_id");

        changeState(id, "\"0\"", body("status", "DISCARDED", "reason", "CONTAMINATED"))
                .andExpect(status().isOk());

        assertThat(reservationStatus(reservation)).isEqualTo("RELEASED");
        assertThat(outbox("inventory.reservation.released").getFirst().get("reason").asString())
                .isEqualTo("UNIT_BLOCKED");
        assertThat(outbox("inventory.unit.discarded").getFirst().get("reservationId").asString())
                .isEqualTo(reservation.toString());
    }
}
