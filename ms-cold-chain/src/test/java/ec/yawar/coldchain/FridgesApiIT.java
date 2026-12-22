package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** The fridge registration and list API against the real database (HU-13). */
class FridgesApiIT extends AbstractFridgeApiIT {

    @Test
    void aFridgeTakesTheDefaultRangeOfItsComponentOrTheAdjustedOne() throws Exception {
        UUID location = UUID.randomUUID();

        register(key(), body("Plasma A", location, "PLASMA", null), "logistics")
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("/api/v1/fridges/")))
                .andExpect(jsonPath("$.tempMin").value(-40.0)).andExpect(jsonPath("$.tempMax").value(-18.0))
                .andExpect(jsonPath("$.component").value("PLASMA"))
                .andExpect(jsonPath("$.locationId").value(location.toString()));
        register(key(), body("Plasma B", location, "PLASMA", "\"tempMin\":-35,\"tempMax\":-20"), "logistics")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tempMin").value(-35.0)).andExpect(jsonPath("$.tempMax").value(-20.0));
    }

    @Test
    void aFridgeOfADemonstrationIsMarkedWhenItIsRegisteredAndNeverByDefault() throws Exception {
        UUID location = UUID.randomUUID();
        String key = key();

        register(key(), body("Real A", location, "PLASMA", null), "logistics")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.demo").value(false));
        register(key(), body("Real B", location, "PLASMA", "\"demo\":false"), "logistics")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.demo").value(false));
        String demo = body("Demo A", location, "PLASMA", "\"demo\":true");
        String created = register(key, demo, "logistics").andExpect(status().isCreated())
                .andExpect(jsonPath("$.demo").value(true)).andReturn().getResponse().getContentAsString();
        assertThat(jdbc.sql("SELECT demo FROM fridge WHERE id = ?")
                .param(UUID.fromString(JsonPath.read(created, "$.id"))).query(Boolean.class).single()).isTrue();

        // The retry returns the stored fridge; the same key for the "real" twin is another request.
        register(key, demo, "logistics").andExpect(status().isCreated()).andExpect(jsonPath("$.demo").value(true));
        register(key, body("Demo A", location, "PLASMA", null), "logistics")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/idempotency-key-reused"));
        register(key(), body("Demo B", location, "PLASMA", "\"demo\":\"yes\""), "logistics")
                .andExpect(status().isBadRequest());
    }

    @Test
    void repeatingTheSameKeyAndFridgeReturnsTheStoredOneAndDifferentDataIsRefused() throws Exception {
        UUID location = UUID.randomUUID();
        String key = key();
        String same = body("Cells A", location, "RED_CELLS", null);
        long before = fridgeRows();

        String first = register(key, same, "logistics").andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        for (int i = 0; i < 3; i++) {
            String again = register(key, same, "logistics").andExpect(status().isCreated()).andReturn().getResponse()
                    .getContentAsString();
            assertThat(again).isEqualTo(first);
        }
        assertThat(fridgeRows()).isEqualTo(before + 1);

        register(key, body("Cells A", location, "PLATELETS", null), "logistics")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/idempotency-key-reused"));
        assertThat(fridgeRows()).isEqualTo(before + 1);
    }

    @Test
    void tenParallelRepeatsOfOneRegistrationStoreOneFridge() throws Exception {
        UUID location = UUID.randomUUID();
        String key = key();
        String same = body("Parallel", location, "WHOLE_BLOOD", null);
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                Callable<String> call = () -> register(key, same, "logistics").andExpect(status().isCreated())
                        .andReturn().getResponse().getContentAsString();
                results.add(pool.submit(call));
            }
            String first = results.get(0).get();
            for (Future<String> result : results) {
                assertThat(result.get()).isEqualTo(first);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM fridge WHERE location_id = ?").param(location).query(Long.class)
                .single()).isEqualTo(1);
    }

    @Test
    void theSameLabelInTheSameLocationIsAConflictWhateverTheKeyAndCase() throws Exception {
        UUID location = UUID.randomUUID();
        register(key(), body("Shelf 1", location, "PLASMA", null), "logistics").andExpect(status().isCreated());

        register(key(), body("SHELF 1", location, "PLASMA", null), "logistics").andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/duplicate-fridge"));
        // Another location may reuse the label.
        register(key(), body("Shelf 1", UUID.randomUUID(), "PLASMA", null), "logistics")
                .andExpect(status().isCreated());
    }

    @Test
    void badRequestsAreProblemDetailsWithoutEchoingTheInput() throws Exception {
        UUID location = UUID.randomUUID();
        register(null, body("A", location, "PLASMA", null), "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/idempotency-key-required"));
        register("short", body("A", location, "PLASMA", null), "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/idempotency-key-invalid"));
        register(key(), body("A", location, "FREEZER", null), "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/invalid-request"));
        register(key(), "{\"label\":\"\",\"component\":\"PLASMA\"}", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("label")).andExpect(jsonPath("$.fields[1]").value("locationId"));
        register(key(), body("A", location, "PLASMA", "\"tempMin\":9,\"tempMax\":3"), "logistics")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/invalid-fridge"))
                .andExpect(jsonPath("$.reason").value("the minimum must be below the maximum"));
        register(key(), body("A", location, "PLASMA", "\"tempMin\":-30"), "logistics")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.reason").value("give both ends of the range or none"));
    }

    @Test
    void onlyLogisticsMayRegisterOrList() throws Exception {
        String valid = body("Nobody", UUID.randomUUID(), "PLASMA", null);
        mvc.perform(post("/api/v1/fridges").header("Idempotency-Key", key()).contentType(MediaType.APPLICATION_JSON)
                .content(valid)).andExpect(status().isUnauthorized());
        for (String other : List.of("donor", "hospital", "recruitment", "administrator", "auditor")) {
            register(key(), valid, other).andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/fridges").with(role(other))).andExpect(status().isForbidden());
        }
    }

    @Test
    void theListShowsEachFridgeWithItsLatestReadingByLabelAndIsPaginated() throws Exception {
        UUID location = UUID.randomUUID();
        String label = "ZList-" + UUID.randomUUID().toString().substring(0, 8);
        String id = JsonPath.read(register(key(), body(label + "-b", location, "RED_CELLS", null), "logistics")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String idA = JsonPath.read(register(key(), body(label + "-a", location, "RED_CELLS", null), "logistics")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        Instant older = Instant.now().minusSeconds(120).truncatedTo(ChronoUnit.SECONDS);
        Instant newer = older.plusSeconds(60);
        // Through the store, as the pipeline does: it also keeps the last reading the list shows.
        readingStore.insertNew(List.of(new ec.yawar.coldchain.domain.Reading(UUID.fromString(id), older, 3.5),
                new ec.yawar.coldchain.domain.Reading(UUID.fromString(id), newer, 4.5)));

        // Other tests leave fridges behind: walk the pages (50 each) until the two of this test have been seen.
        StringBuilder pages = new StringBuilder();
        for (int number = 0; number < 200 && !(pages.indexOf(label + "-a") >= 0 && pages.indexOf(label + "-b") >= 0);
                number++) {
            pages.append(mvc.perform(get("/api/v1/fridges?size=50&page=" + number).with(role("logistics")))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        }
        String page = pages.toString();
        assertThat(page).contains("\"label\":\"" + label + "-a\"").contains("\"label\":\"" + label + "-b\"");
        assertThat(page.indexOf(label + "-a")).isLessThan(page.indexOf(label + "-b"));

        mvc.perform(get("/api/v1/fridges/" + id).with(role("logistics")))
                .andExpect(jsonPath("$.lastReading.temperature").value(4.5))
                .andExpect(jsonPath("$.lastReading.measuredAt").value(newer.toString()));
        mvc.perform(get("/api/v1/fridges/" + idA).with(role("logistics")))
                .andExpect(jsonPath("$.lastReading").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get("/api/v1/fridges?page=0&size=1").with(role("logistics"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.size").value(1));
        mvc.perform(get("/api/v1/fridges?size=51").with(role("logistics"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/fridges?page=-1").with(role("logistics"))).andExpect(status().isBadRequest());
    }
}
