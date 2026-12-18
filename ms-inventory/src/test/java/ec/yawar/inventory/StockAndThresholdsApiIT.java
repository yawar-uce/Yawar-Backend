package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.inventory.application.ReservationService;
import ec.yawar.inventory.application.ReservationService.ReserveRequest;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * Aggregated stock (HU-19, HU-21), the dashboard summary, the thresholds (RF-23) and the stock-low event (HU-22)
 * through the whole stack.
 */
class StockAndThresholdsApiIT extends AbstractInventoryIT {

    private static final String STOCK = "/api/v1/stock";
    private static final String THRESHOLDS = "/api/v1/thresholds";
    private static final UUID QUITO = UUID.randomUUID();
    private static final UUID CUENCA = UUID.randomUUID();

    @Autowired ReservationService reservations;

    private static Map<String, Object> rule(UUID bank, String bloodType, int minimum) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (bank != null) {
            m.put("bankId", bank.toString());
        }
        m.put("bloodType", bloodType);
        m.put("minimum", minimum);
        return m;
    }

    @SafeVarargs
    private static Map<String, Object> thresholds(Integer defaultMinimum, Map<String, Object>... rules) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (defaultMinimum != null) {
            m.put("defaultMinimum", defaultMinimum);
        }
        m.put("rules", new ArrayList<>(List.of(rules)));
        return m;
    }

    private ResultActions replace(String ifMatch, Map<String, Object> body) throws Exception {
        MockHttpServletRequestBuilder request = put(THRESHOLDS).with(administrator())
                .contentType(MediaType.APPLICATION_JSON).content(json(body));
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return mvc.perform(request);
    }

    // --- stock --------------------------------------------------------------------------------------------------

    @Test
    void stockCountsAvailableUnexpiredUnitsByBankTypeAndComponent() throws Exception {
        available(BloodType.O_POS, Component.RBC, QUITO, 9);
        available(BloodType.O_POS, Component.RBC, QUITO, 4);
        available(BloodType.O_POS, Component.PLASMA, QUITO, 100);
        available(BloodType.A_NEG, Component.RBC, CUENCA, 7);
        // None of these count: not available, or already expired.
        unit(UnitStatus.QUARANTINE, BloodType.O_POS, Component.RBC, QUITO, NOW.plus(Duration.ofDays(4)), null);
        unit(UnitStatus.RESERVED, BloodType.O_POS, Component.RBC, QUITO, NOW.plus(Duration.ofDays(4)), null);
        unit(UnitStatus.AVAILABLE, BloodType.O_POS, Component.RBC, QUITO, NOW.minusSeconds(1), null);

        mvc.perform(get(STOCK).with(hospital()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generatedAt").value(NOW.toString()))
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='O_POS' && @.component=='RBC')].available",
                        contains(2)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='O_POS' && @.component=='RBC')].earliestExpiry",
                        contains(NOW.plus(Duration.ofDays(4)).toString())))
                .andExpect(jsonPath("$.items[?(@.bloodType=='O_POS' && @.component=='PLASMA')].available",
                        contains(1)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='A_NEG')].bankId", contains(CUENCA.toString())))
                // Aggregates only: no unit, donation or donor identifiers.
                .andExpect(jsonPath("$.items[0].id").doesNotExist())
                .andExpect(jsonPath("$.items[0].donationId").doesNotExist());
    }

    @Test
    void everyStockLineTellsAHospitalWhetherItIsBelowItsMinimum() throws Exception {
        defaultMinimum(2);
        // O_NEG needs 3 in Quito and 1 everywhere else: the rule of the bank wins over the rule of the type.
        jdbc.sql("INSERT INTO stock_threshold (bank_id, blood_type, minimum) VALUES (?, 'O_NEG', 3)").param(QUITO)
                .update();
        jdbc.sql("INSERT INTO stock_threshold (bank_id, blood_type, minimum) VALUES (NULL, 'O_NEG', 1)").update();
        available(BloodType.O_NEG, Component.RBC, QUITO, 9);
        available(BloodType.O_NEG, Component.RBC, QUITO, 9);     // 2 < 3: critical
        available(BloodType.O_NEG, Component.RBC, CUENCA, 9);    // 1 = 1: at the minimum, not critical
        available(BloodType.A_POS, Component.PLASMA, QUITO, 9);  // 1 < 2 (default): critical
        available(BloodType.B_POS, Component.RBC, QUITO, 9);
        available(BloodType.B_POS, Component.RBC, QUITO, 9);     // 2 = 2 (default): not critical
        // An expired unit does not count towards the minimum either.
        unit(UnitStatus.AVAILABLE, BloodType.A_POS, Component.PLASMA, QUITO, NOW.minusSeconds(1), null);

        mvc.perform(get(STOCK).with(hospital()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(4)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='O_NEG' && @.bankId=='" + QUITO + "')].critical",
                        contains(true)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='O_NEG' && @.bankId=='" + CUENCA + "')].critical",
                        contains(false)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='A_POS')].critical", contains(true)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='B_POS')].critical", contains(false)))
                // What the front already reads is still there.
                .andExpect(jsonPath("$.items[?(@.bloodType=='B_POS')].available", contains(2)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='B_POS')].earliestExpiry",
                        contains(NOW.plus(Duration.ofDays(9)).toString())));
        // Reading the stock is a query: it raises no alert and publishes nothing.
        assertThat(jdbc.sql("SELECT count(*) FROM stock_alert").query(Long.class).single()).isZero();
        assertThat(outboxCount("inventory.stock.critical")).isZero();
    }

    @Test
    void aStockThatRanOutIsListedWithZeroAsCriticalWhileItHasAMinimum() throws Exception {
        defaultMinimum(2);
        // Quito O_NEG RBC: its only unit is reserved, so none is available and 0 < 2.
        unit(UnitStatus.RESERVED, BloodType.O_NEG, Component.RBC, QUITO, NOW.plus(Duration.ofDays(9)), null);
        // Cuenca A_POS PLASMA: every unit left and the shortage was noticed (its alert is still raised).
        jdbc.sql("INSERT INTO stock_alert (bank_id, blood_type, component, critical) VALUES (?, 'A_POS', 'PLASMA', "
                + "true)").param(CUENCA).update();
        // Quito A_POS PLASMA: its only unit expired while AVAILABLE; it does not count.
        unit(UnitStatus.AVAILABLE, BloodType.A_POS, Component.PLASMA, QUITO, NOW.minusSeconds(1), null);
        // Quito AB_NEG RBC ran out too, but its minimum is 0: it is short of nothing and has no line.
        jdbc.sql("INSERT INTO stock_threshold (bank_id, blood_type, minimum) VALUES (NULL, 'AB_NEG', 0)").update();
        unit(UnitStatus.RESERVED, BloodType.AB_NEG, Component.RBC, QUITO, NOW.plus(Duration.ofDays(9)), null);
        // A line with stock is as before.
        available(BloodType.B_POS, Component.RBC, QUITO, 9);
        available(BloodType.B_POS, Component.RBC, QUITO, 9);

        mvc.perform(get(STOCK).with(hospital()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(4)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='O_NEG')].bankId", contains(QUITO.toString())))
                .andExpect(jsonPath("$.items[?(@.bloodType=='O_NEG')].component", contains("RBC")))
                .andExpect(jsonPath("$.items[?(@.bloodType=='O_NEG')].available", contains(0)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='O_NEG')].critical", contains(true)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='O_NEG')].earliestExpiry", contains(nullValue())))
                .andExpect(jsonPath("$.items[?(@.bloodType=='A_POS' && @.bankId=='" + CUENCA + "')].available",
                        contains(0)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='A_POS' && @.bankId=='" + CUENCA + "')].critical",
                        contains(true)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='A_POS' && @.bankId=='" + QUITO + "')].available",
                        contains(0)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='A_POS' && @.bankId=='" + QUITO + "')].critical",
                        contains(true)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='AB_NEG')]", hasSize(0)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='B_POS')].available", contains(2)))
                .andExpect(jsonPath("$.items[?(@.bloodType=='B_POS')].critical", contains(false)));
        // The filters reach the lines without stock too.
        mvc.perform(get(STOCK).param("bankId", CUENCA.toString()).with(hospital()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].bloodType").value("A_POS"))
                .andExpect(jsonPath("$.items[0].available").value(0));
        mvc.perform(get(STOCK).param("bloodType", "O_NEG").param("component", "RBC").with(hospital()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].critical").value(true));
        mvc.perform(get(STOCK).param("component", "PLATELETS").with(hospital()))
                .andExpect(jsonPath("$.items", hasSize(0)));
        // Still a query: no alert raised or cleared, nothing published.
        assertThat(jdbc.sql("SELECT count(*) FROM stock_alert").query(Long.class).single()).isEqualTo(1);
        assertThat(outboxCount("inventory.stock.critical")).isZero();
    }

    @Test
    void stockCanBeFilteredAndAMalformedFilterIs400() throws Exception {
        available(BloodType.O_POS, Component.RBC, QUITO, 9);
        available(BloodType.O_POS, Component.RBC, CUENCA, 9);
        available(BloodType.B_POS, Component.PLATELETS, QUITO, 2);

        mvc.perform(get(STOCK).with(auditor()).param("bankId", QUITO.toString()))
                .andExpect(jsonPath("$.items", hasSize(2)));
        mvc.perform(get(STOCK).with(auditor()).param("bloodType", "O_POS").param("component", "RBC"))
                .andExpect(jsonPath("$.items", hasSize(2)));
        mvc.perform(get(STOCK).with(auditor()).param("bloodType", "AB_NEG"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(0)));
        expectProblem(mvc.perform(get(STOCK).with(auditor()).param("component", "SERUM")), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", contains("component")));
        expectProblem(mvc.perform(get(STOCK).with(auditor()).param("bankId", "quito")), 400, "invalid-request");
    }

    @Test
    void theSummaryCountsStockByTypeQuarantineAndUnitsAboutToExpire() throws Exception {
        defaultMinimum(2);
        available(BloodType.O_POS, Component.RBC, QUITO, 3);   // expires within the 7-day window
        available(BloodType.O_POS, Component.RBC, QUITO, 20);
        available(BloodType.AB_NEG, Component.PLASMA, CUENCA, 200);
        unit(UnitStatus.QUARANTINE, null, Component.WHOLE_BLOOD, QUITO, NOW.plus(Duration.ofDays(30)), null);
        unit(UnitStatus.QUARANTINE, BloodType.A_POS, Component.RBC, CUENCA, NOW.plus(Duration.ofDays(30)), null);
        unit(UnitStatus.RESERVED, BloodType.O_POS, Component.RBC, QUITO, NOW.plus(Duration.ofDays(5)), null);
        unit(UnitStatus.IN_TRANSIT, BloodType.O_POS, Component.RBC, QUITO, NOW.plus(Duration.ofDays(5)), null);
        unit(UnitStatus.DISCARDED, BloodType.O_POS, Component.RBC, QUITO, NOW.plus(Duration.ofDays(5)), null);
        // The alert of a stock that is below its minimum, as the stock monitor leaves it.
        jdbc.sql("INSERT INTO stock_alert (bank_id, blood_type, component, critical) VALUES (?, 'AB_NEG', "
                + "'PLASMA', true)").param(CUENCA).update();

        mvc.perform(get(STOCK + "/summary").with(logistics()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.byBloodType", hasSize(8)))
                .andExpect(jsonPath("$.byBloodType[?(@.bloodType=='O_POS')].available", contains(2)))
                .andExpect(jsonPath("$.byBloodType[?(@.bloodType=='AB_NEG')].available", contains(1)))
                .andExpect(jsonPath("$.byBloodType[?(@.bloodType=='B_POS')].available", contains(0)))
                .andExpect(jsonPath("$.available").value(3))
                .andExpect(jsonPath("$.quarantined").value(2))
                .andExpect(jsonPath("$.reserved").value(1))
                .andExpect(jsonPath("$.inTransit").value(1))
                .andExpect(jsonPath("$.expiringSoon").value(1))
                .andExpect(jsonPath("$.expiringWithinDays").value(7))
                .andExpect(jsonPath("$.critical", hasSize(1)))
                .andExpect(jsonPath("$.critical[0].bloodType").value("AB_NEG"));
        mvc.perform(get(STOCK + "/summary").with(logistics()).param("bankId", QUITO.toString()))
                .andExpect(jsonPath("$.available").value(2))
                .andExpect(jsonPath("$.quarantined").value(1))
                .andExpect(jsonPath("$.critical", hasSize(0)));
    }

    // --- thresholds ---------------------------------------------------------------------------------------------

    @Test
    void anAdministratorReplacesTheThresholdsWithIfMatch() throws Exception {
        mvc.perform(get(THRESHOLDS).with(auditor()))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.defaultMinimum").value(0))
                .andExpect(jsonPath("$.rules", hasSize(0)));

        replace("\"0\"", thresholds(5, rule(null, "O_NEG", 10), rule(QUITO, "O_NEG", 20)))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.defaultMinimum").value(5))
                .andExpect(jsonPath("$.rules", hasSize(2)))
                .andExpect(jsonPath("$.version").value(1));

        mvc.perform(get(THRESHOLDS).with(logistics()))
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.rules[?(@.bankId=='" + QUITO + "')].minimum", contains(20)));
        // The body replaces everything: the rules that are not sent are gone.
        replace("\"1\"", thresholds(3)).andExpect(status().isOk()).andExpect(jsonPath("$.rules", hasSize(0)));
        assertThat(jdbc.sql("SELECT count(*) FROM stock_threshold").query(Long.class).single()).isZero();
    }

    @Test
    void replacingNeedsIfMatchAndTheCurrentVersion() throws Exception {
        expectProblem(replace(null, thresholds(5)), 428, "if-match-required");
        expectProblem(replace("\"9\"", thresholds(5)), 412, "stale-thresholds");
        expectProblem(replace("*", thresholds(5)), 412, "stale-thresholds");

        replace("\"0\"", thresholds(5)).andExpect(status().isOk());
        // The administrator who still holds version 0 loses.
        expectProblem(replace("\"0\"", thresholds(9)), 412, "stale-thresholds");
        assertThat(jdbc.sql("SELECT default_minimum FROM threshold_config").query(Integer.class).single())
                .isEqualTo(5);
    }

    @Test
    void invalidThresholdsAreRefused() throws Exception {
        expectProblem(replace("\"0\"", thresholds(null)), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", contains("defaultMinimum")));
        expectProblem(replace("\"0\"", thresholds(-1)), 400, "invalid-request");
        expectProblem(replace("\"0\"", thresholds(5, rule(null, "O_NEG", 10001))), 400, "invalid-request");
        expectProblem(replace("\"0\"", thresholds(5, rule(null, "O+", 1))), 400, "invalid-request");
        expectProblem(replace("\"0\"", thresholds(5, rule(QUITO, "O_NEG", 1), rule(QUITO, "O_NEG", 2))), 422,
                "invalid-thresholds").andExpect(jsonPath("$.reason").exists());
        assertThat(jdbc.sql("SELECT version FROM threshold_config").query(Long.class).single()).isZero();
    }

    // --- stock low (HU-22) --------------------------------------------------------------------------------------

    @Test
    void raisingAThresholdAboveTheStockPublishesStockCriticalAtOnce() throws Exception {
        available(BloodType.O_NEG, Component.RBC, QUITO, 9);
        available(BloodType.O_NEG, Component.RBC, QUITO, 9);
        available(BloodType.A_POS, Component.RBC, QUITO, 9);

        replace("\"0\"", thresholds(0, rule(QUITO, "O_NEG", 3))).andExpect(status().isOk());

        List<JsonNode> critical = outbox("inventory.stock.critical");
        assertThat(critical).hasSize(1);
        JsonNode event = critical.getFirst();
        assertThat(event.get("bankId").asString()).isEqualTo(QUITO.toString());
        assertThat(event.get("bloodType").asString()).isEqualTo("O_NEG");
        assertThat(event.get("component").asString()).isEqualTo("RBC");
        assertThat(event.get("available").asLong()).isEqualTo(2);
        assertThat(event.get("minimum").asInt()).isEqualTo(3);
    }

    @Test
    void aReservationThatTakesTheStockBelowItsMinimumPublishesStockCriticalOnce() throws Exception {
        defaultMinimum(3);
        for (int i = 1; i <= 4; i++) {
            available(BloodType.B_NEG, Component.RBC, QUITO, i);
        }

        // 4 → 3: at the minimum, not below it.
        reservations.reserve(new ReserveRequest(UUID.randomUUID(), UUID.randomUUID(), null, BloodType.B_NEG,
                Component.RBC, 1));
        assertThat(outboxCount("inventory.stock.critical")).isZero();

        // 3 → 2: below. 2 → 1: still below, and no second event.
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        reservations.reserve(new ReserveRequest(second, UUID.randomUUID(), null, BloodType.B_NEG, Component.RBC, 1));
        reservations.reserve(new ReserveRequest(third, UUID.randomUUID(), null, BloodType.B_NEG, Component.RBC, 1));
        assertThat(outboxCount("inventory.stock.critical")).isEqualTo(1);
        assertThat(outbox("inventory.stock.critical").getFirst().get("available").asLong()).isEqualTo(2);

        // One release is not enough (2 < 3): the alert stays raised. The second one brings the stock back to its
        // minimum and clears it, so the next shortage is a new event.
        reservations.release(second);
        assertThat(jdbc.sql("SELECT critical FROM stock_alert").query(Boolean.class).single()).isTrue();
        reservations.release(third);
        assertThat(jdbc.sql("SELECT critical FROM stock_alert").query(Boolean.class).single()).isFalse();
        assertThat(outboxCount("inventory.stock.critical")).isEqualTo(1);

        reservations.reserve(new ReserveRequest(UUID.randomUUID(), UUID.randomUUID(), null, BloodType.B_NEG,
                Component.RBC, 1));
        assertThat(outboxCount("inventory.stock.critical")).isEqualTo(2);
    }
}
