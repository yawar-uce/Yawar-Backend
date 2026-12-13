package ec.yawar.coldchain;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/**
 * YAW-244 scenario 8 (derived from RNF-10 and the problem-details rule): given requests with parameters that are not
 * allowed, when logistics sends them, then each is a 400 {@code application/problem+json} with the English type code
 * {@code invalid-request}, a Spanish title, the names of the offending parameters, and no query value echoed back.
 */
class Yaw244Sc8AcceptanceIT extends AbstractDashboardIT {

    @Test
    void yaw244_sc8_badParametersAreProblemDetailsInSpanishWithoutEchoingTheInput() throws Exception {
        UUID fridge = dashFridge("sc8");
        String history = "/api/v1/fridges/" + fridge + "/excursions";
        List<String> bad = List.of(
                "/api/v1/fridges?size=51", "/api/v1/fridges?size=0", "/api/v1/fridges?page=-1",
                "/api/v1/fridges?status=SECRET-VALUE",
                history + "?status=SECRET-VALUE", history + "?from=SECRET-VALUE",
                history + "?from=2026-12-02T00:00:00Z&to=2026-12-01T00:00:00Z",
                history + "?from=2024-01-01T00:00:00Z&to=2026-01-01T00:00:00Z", history + "?size=100");

        for (String uri : bad) {
            getAs(uri, "logistics").andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/invalid-request"))
                    .andExpect(jsonPath("$.title").value("Datos no válidos"))
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.fields").isNotEmpty())
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("SECRET-VALUE"))));
        }
        // A path that is not an id is a problem too (its `instance` is the request path, as RFC 7807 says).
        getAs("/api/v1/fridges/not-an-id", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/invalid-request"));
    }
}
