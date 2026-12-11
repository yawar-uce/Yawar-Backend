package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** HU-03 · Complete my profile whenever I want, through {@code PUT /api/v1/donors/me}. */
class Hu03CompleteProfileIT extends AbstractDonorsIT {

    private static final String COMPLETE = """
            {"birthDate":"1996-03-14","sex":"FEMALE","bloodType":"A-"}""";

    @Test
    void hu03_sc1_completingTheProfileClearsTheNoticeAndPublishesProfileCompletedOnce() throws Exception {
        UUID sub = registered();

        save(sub, "\"0\"", COMPLETE).andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.profileComplete").value(true))
                .andExpect(jsonPath("$.missingFields").isEmpty())
                .andExpect(jsonPath("$.bloodType").value("A-"));
        save(sub, "\"1\"", """
                {"birthDate":"1996-03-14","sex":"FEMALE","weightKg":60}""").andExpect(status().isOk());

        assertThat(events(sub)).containsExactly("donors.donor.registered", "donors.profile.completed");
        String payload = jdbc.sql("SELECT payload::text FROM outbox WHERE event_type = 'donors.profile.completed' "
                + "AND aggregate_id = (SELECT id::text FROM donor WHERE user_id = ?)").param(sub)
                .query(String.class).single();
        assertThat(payload).contains("birthDate", "sex").doesNotContain("1996", "FEMALE", "A-", "bloodType");
    }

    /** Scenario 2: "Later" leaves the donor free; a partial save is accepted and nothing is required. */
    @Test
    void hu03_sc2_anIncompleteProfileIsNeverBlocked() throws Exception {
        UUID sub = registered();

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(status().isOk())
                .andExpect(jsonPath("$.profileComplete").value(false));
        save(sub, "\"0\"", "{\"weightKg\":72.5}").andExpect(status().isOk())
                .andExpect(jsonPath("$.profileComplete").value(false))
                .andExpect(jsonPath("$.missingFields.length()").value(2));

        assertThat(events(sub)).containsExactly("donors.donor.registered");
    }

    @Test
    void aStaleOrMissingVersionChangesNothing() throws Exception {
        UUID sub = registered();
        save(sub, "\"0\"", "{\"weightKg\":70}").andExpect(status().isOk());

        save(sub, "\"0\"", COMPLETE).andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/stale-profile"));
        save(sub, "W/\"1\"", COMPLETE).andExpect(status().isPreconditionFailed());
        mvc.perform(put("/api/v1/donors/me").with(donorToken(sub)).contentType(MediaType.APPLICATION_JSON)
                .content(COMPLETE)).andExpect(status().isPreconditionRequired());

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.birthDate").isEmpty());
    }

    @Test
    void ofTwoSimultaneousSavesOfTheSameVersionOnlyOneWins() throws Exception {
        UUID sub = registered();
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<Integer>> saves = List.of("70", "80").stream()
                .map(weight -> CompletableFuture.supplyAsync(() -> {
                    try {
                        start.await();
                        return save(sub, "\"0\"", "{\"birthDate\":\"1990-01-01\",\"sex\":\"MALE\",\"weightKg\":" + weight + "}")
                                .andReturn().getResponse().getStatus();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                })).toList();
        start.countDown();

        assertThat(saves.stream().map(CompletableFuture::join)).containsExactlyInAnyOrder(200, 412);
        assertThat(events(sub)).containsExactly("donors.donor.registered", "donors.profile.completed");
    }

    @Test
    void invalidValuesAreRejectedWithoutEchoingThem() throws Exception {
        UUID sub = registered();

        for (String body : List.of("{\"birthDate\":\"2999-01-01\"}", "{\"weightKg\":0}", "{\"bloodType\":\"Z+\"}",
                "{\"sex\":\"OTHER-VALUE\"}", "not json")) {
            String response = save(sub, "\"0\"", body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/invalid-profile"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(response).doesNotContain("2999", "Z+", "OTHER-VALUE");
        }
    }

    @Test
    void anAccountWithoutAProfileCannotSaveOne() throws Exception {
        save(UUID.randomUUID(), "\"0\"", COMPLETE).andExpect(status().isNotFound());
    }

    private UUID registered() throws Exception {
        UUID sub = UUID.randomUUID();
        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(status().isOk());
        return sub;
    }

    private ResultActions save(UUID sub, String ifMatch, String body) throws Exception {
        return mvc.perform(put("/api/v1/donors/me").with(donorToken(sub)).header("If-Match", ifMatch)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private List<String> events(UUID sub) {
        // The eligibility snapshots have their own tests (EligibilityPublicationIT).
        return jdbc.sql("SELECT event_type FROM outbox WHERE event_type <> 'donors.eligibility.changed' "
                        + "AND aggregate_id = (SELECT id::text FROM donor WHERE user_id = ?) "
                        + "ORDER BY aggregate_version")
                .param(sub).query(String.class).list();
    }
}
