package ec.yawar.campaigns.interfaces.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ec.yawar.campaigns.application.CampaignService;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * When MongoDB does not answer the API says so with a code of its own and when to come back (503
 * {@code campaigns-unavailable}, {@code Retry-After}), instead of a 500. The database is played by a use case that
 * fails as the driver does.
 */
class DatabaseDownProblemTest {

    private final CampaignService campaigns = mock(CampaignService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new CampaignController(campaigns))
            .setControllerAdvice(new ProblemExceptionHandler(campaigns)).build();

    @Test
    void aReadWhileTheDatabaseDoesNotAnswer_is503WithRetryAfter() throws Exception {
        when(campaigns.list(any(), anyInt(), anyInt()))
                .thenThrow(new DataAccessResourceFailureException("Timed out while waiting for a server"));

        assertUnavailable(send(get("/api/v1/campaigns")));
    }

    @Test
    void aWriteWhoseTransactionCannotStart_is503WithRetryAfter() throws Exception {
        UUID id = UUID.randomUUID();
        when(campaigns.cancel(any(), any())).thenThrow(new CannotCreateTransactionException("no session"));
        when(campaigns.get(id)).thenThrow(new DataAccessResourceFailureException("connection refused"));

        assertUnavailable(send(post("/api/v1/campaigns/" + id + "/cancel").header("If-Match", "\"2\"")));
        assertUnavailable(send(get("/api/v1/campaigns/" + id)));
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) {
        try {
            return mvc.perform(request).andReturn().getResponse();
        } catch (Exception unhandled) {
            return fail("no handler took the failure of the database: " + unhandled.getCause());
        }
    }

    private static void assertUnavailable(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Retry-After")).isEqualTo("5");
        assertThat(response.getContentType()).startsWith("application/problem+json");
        JsonNode problem = JsonMapper.builder().build().readTree(response.getContentAsString(StandardCharsets.UTF_8));
        assertThat(problem.path("type").asString()).isEqualTo("https://yawar.ec/problems/campaigns-unavailable");
        assertThat(problem.path("title").asString()).isEqualTo("Servicio no disponible");
        assertThat(problem.path("detail").asString())
                .isEqualTo("No pudimos consultar las campañas. Intenta de nuevo en unos segundos.");
        assertThat(problem.path("status").asInt()).isEqualTo(503);
        // Nothing of the failure goes back.
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).doesNotContain("Timed out", "session",
                "refused");
    }
}
