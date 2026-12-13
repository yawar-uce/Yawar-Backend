package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The statuses no rule of the service explains (an unknown path, method or body type, an unexpected failure) are
 * problem documents with a code too, never Spring Boot's own error JSON.
 */
class GenericProblemsIT extends AbstractDonorsIT {

    private static final String TYPE = "https://yawar.ec/problems/";

    @Test
    void anUnknownPathIsA404Problem() throws Exception {
        mvc.perform(get("/api/v1/donors/me/nothing").with(donorToken(UUID.randomUUID())))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(TYPE + "not-found"))
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void aMethodThePathDoesNotTakeIsA405ProblemThatKeepsAllow() throws Exception {
        mvc.perform(patch("/api/v1/donors/me").with(donorToken(UUID.randomUUID())))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().exists(HttpHeaders.ALLOW))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(TYPE + "method-not-allowed"))
                .andExpect(jsonPath("$.status").value(405));
    }

    @Test
    void aBodyThatIsNotJsonIsA415Problem() throws Exception {
        mvc.perform(put("/api/v1/donors/me").with(donorToken(UUID.randomUUID())).header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.TEXT_PLAIN).content("hello"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(TYPE + "unsupported-media-type"))
                .andExpect(jsonPath("$.status").value(415));
    }

    /** What the container does with a failure nobody handled: an ERROR dispatch to the error path with the status. */
    private static MockHttpServletRequestBuilder errorDispatch(int status) {
        return get("/error").with(request -> {
            request.setDispatcherType(DispatcherType.ERROR);
            return request;
        }).requestAttr(RequestDispatcher.ERROR_STATUS_CODE, status)
                .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/api/v1/donors/me")
                .requestAttr(RequestDispatcher.ERROR_EXCEPTION, new IllegalStateException("secret detail"));
    }

    @Test
    void anUnexpectedFailureIsA500ProblemThatSaysNothingAboutIt() throws Exception {
        String body = mvc.perform(errorDispatch(500))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(TYPE + "internal-error"))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.instance").value("/api/v1/donors/me"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("secret detail", "IllegalStateException", "trace");
    }

    @Test
    void aStatusWithoutACodeOfItsOwnHasNoType() throws Exception {
        // about:blank is the default of a problem, so it is not written.
        mvc.perform(errorDispatch(406))
                .andExpect(status().isNotAcceptable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").doesNotExist())
                .andExpect(jsonPath("$.status").value(406));
    }

    @Test
    void theErrorPathItselfIsNotOpenToCallers() throws Exception {
        mvc.perform(get("/error")).andExpect(status().isUnauthorized());
    }
}
