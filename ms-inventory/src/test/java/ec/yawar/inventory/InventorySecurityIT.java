package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Who may call what (defence in depth behind the API Gateway), with the real realm roles: logistics change units,
 * administrators set thresholds, auditors only read, hospitals see the aggregated stock and nothing else, donors and
 * recruitment get nothing. A request that is refused changes nothing.
 */
class InventorySecurityIT extends AbstractInventoryIT {

    private static final List<String> ALL_ROLES =
            List.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent");
    private static final UUID BANK = UUID.randomUUID();

    private UUID quarantined() {
        return unit(UnitStatus.QUARANTINE, null, Component.WHOLE_BLOOD, BANK, NOW.plus(Duration.ofDays(30)), null);
    }

    /** Every role outside {@code allowed} gets 403; every role inside gets something else. */
    private void assertOnly(Set<String> allowed, Supplier<MockHttpServletRequestBuilder> request) throws Exception {
        for (String role : ALL_ROLES) {
            int status = mvc.perform(request.get().with(role(role))).andReturn().getResponse().getStatus();
            if (allowed.contains(role)) {
                assertThat(status).as("role %s is allowed", role).isNotIn(401, 403);
            } else {
                assertThat(status).as("role %s is forbidden", role).isEqualTo(403);
            }
        }
        mvc.perform(request.get()).andExpect(status().isUnauthorized());
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body).header("If-Match", "\"0\"");
    }

    @Test
    void aggregatedStockIsForHospitalsStaffAndTheAgent() throws Exception {
        assertOnly(Set.of("hospital", "logistics", "administrator", "auditor", "agent"),
                () -> get("/api/v1/stock"));
    }

    @Test
    void theSummaryAndTheUnitsAreForStaffOnly() throws Exception {
        UUID unit = available(BloodType.O_POS, Component.RBC, BANK, 5);
        Set<String> staff = Set.of("logistics", "administrator", "auditor");

        assertOnly(staff, () -> get("/api/v1/stock/summary"));
        assertOnly(staff, () -> get("/api/v1/units"));
        assertOnly(staff, () -> get("/api/v1/units/" + unit));
        assertOnly(staff, () -> get("/api/v1/thresholds"));
    }

    @Test
    void theHistoryOfAUnitIsForLogisticsAdministratorsAndAuditorsOnly() throws Exception {
        UUID unit = available(BloodType.O_POS, Component.RBC, BANK, 5);

        assertOnly(Set.of("logistics", "administrator", "auditor"), () -> get("/api/v1/units/" + unit + "/history"));

        // Allowed means answered, not just let through; and nobody writes to the history over REST.
        for (String role : List.of("logistics", "administrator", "auditor")) {
            mvc.perform(get("/api/v1/units/" + unit + "/history").with(role(role))).andExpect(status().isOk());
        }
        for (String role : ALL_ROLES) {
            mvc.perform(post("/api/v1/units/" + unit + "/history").with(role(role)))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void aHospitalSeesNoUnitNotEvenByGuessingItsId() throws Exception {
        UUID unit = available(BloodType.O_POS, Component.RBC, BANK, 5);

        mvc.perform(get("/api/v1/units/" + unit).with(hospital())).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/units").with(hospital()).param("bankId", BANK.toString()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/units/" + unit + "/history").with(hospital())).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/stock/summary").with(hospital())).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/stock").with(hospital())).andExpect(status().isOk());
    }

    @Test
    void onlyLogisticsChangeUnits() throws Exception {
        UUID toRelease = quarantined();
        UUID toDiscard = quarantined();

        assertOnly(Set.of("logistics"), () -> json(post("/api/v1/units/" + toRelease + "/release"),
                "{\"bloodType\":\"O_POS\"}"));
        assertOnly(Set.of("logistics"), () -> json(patch("/api/v1/units/" + toDiscard + "/state"),
                "{\"status\":\"DISCARDED\",\"reason\":\"DAMAGED\"}"));

        // Exactly one write each went through: the one of logistics.
        assertThat(unitRow(toRelease)).containsEntry("status", "AVAILABLE").containsEntry("version", 1L);
        assertThat(unitRow(toDiscard)).containsEntry("status", "DISCARDED").containsEntry("version", 1L);
    }

    @Test
    void anAuditorAndAnAdministratorCannotChangeAUnit() throws Exception {
        UUID unit = quarantined();

        for (String role : List.of("auditor", "administrator", "hospital")) {
            mvc.perform(json(post("/api/v1/units/" + unit + "/release"), "{\"bloodType\":\"O_POS\"}")
                    .with(role(role))).andExpect(status().isForbidden());
            mvc.perform(json(patch("/api/v1/units/" + unit + "/state"),
                    "{\"status\":\"DISCARDED\",\"reason\":\"DAMAGED\"}").with(role(role)))
                    .andExpect(status().isForbidden());
        }

        assertThat(unitRow(unit)).containsEntry("status", "QUARANTINE").containsEntry("version", 0L);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single()).isZero();
    }

    @Test
    void onlyAnAdministratorReplacesTheThresholds() throws Exception {
        assertOnly(Set.of("administrator"),
                () -> json(put("/api/v1/thresholds"), "{\"defaultMinimum\":4,\"rules\":[]}"));

        assertThat(jdbc.sql("SELECT default_minimum FROM threshold_config").query(Integer.class).single())
                .isEqualTo(4);
        assertThat(jdbc.sql("SELECT version FROM threshold_config").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void whatIsNotListedIsDeniedForEveryone() throws Exception {
        for (String role : ALL_ROLES) {
            mvc.perform(get("/api/v1/reservations").with(role(role))).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/units").with(role(role))).andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/units/" + UUID.randomUUID() + "/reservations").with(role(role)))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void healthAndTheContractAreOpen() throws Exception {
        mvc.perform(get("/health/live")).andExpect(status().isOk());
        mvc.perform(get("/health/ready")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }
}
