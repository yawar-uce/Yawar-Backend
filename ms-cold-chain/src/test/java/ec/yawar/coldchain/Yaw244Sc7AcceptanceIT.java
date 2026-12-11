package ec.yawar.coldchain;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/**
 * YAW-244 scenario 7 (derived from T01 and the role rules of ADR-049): given the dashboard endpoints, when a donor, any
 * other role or nobody calls them, then they get 403 (401 without a token) with an empty body, so nothing about the
 * cold chain leaks; logistics gets its data. A fridge that does not exist is a 404 problem that says nothing else.
 */
class Yaw244Sc7AcceptanceIT extends AbstractDashboardIT {

    @Test
    void yaw244_sc7_onlyLogisticsSeesTheColdChainDashboard() throws Exception {
        UUID fridge = dashFridge("sc7");
        List<String> uris = List.of("/api/v1/fridges", "/api/v1/fridges/summary", "/api/v1/fridges/" + fridge,
                "/api/v1/fridges/" + fridge + "/excursions", "/api/v1/fridges/" + fridge + "/readings");

        for (String uri : uris) {
            mvc.perform(get(uri)).andExpect(status().isUnauthorized());
            for (String role : List.of("donor", "hospital", "recruitment", "administrator", "auditor")) {
                getAs(uri, role).andExpect(status().isForbidden()).andExpect(content().string(""));
            }
            getAs(uri, "logistics").andExpect(status().isOk());
        }
        getAs("/api/v1/fridges/" + UUID.randomUUID(), "logistics").andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/fridge-not-found"));
    }
}
