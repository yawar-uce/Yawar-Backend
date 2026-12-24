package ec.yawar.traceability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ec.yawar.traceability.application.ledger.RecordEvent;
import ec.yawar.traceability.domain.chain.ChainEvent;
import ec.yawar.traceability.domain.chain.Story;
import ec.yawar.traceability.domain.ledger.DomainEvent;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;

/** What the tests of the API share: a story in the ledger and answers read as JSON. */
abstract class ApiIT extends AbstractTraceabilityIT {

    static final String BASE = "/api/v1/traceability";

    @Autowired RecordEvent recordEvent;

    void record(Story story) {
        for (ChainEvent e : story.events) {
            recordEvent.record(new DomainEvent(e.eventId(), e.eventType(), e.aggregateId(), e.aggregateVersion(),
                    e.occurredAt(), e.producer(), "corr-1", codec.mapper().writeValueAsString(e.payload())));
        }
    }

    MockHttpServletResponse call(String path, String... roles) throws Exception {
        var request = get(BASE + path);
        MockHttpServletResponse response = mvc.perform(roles.length == 0 ? request : request.with(as(roles)))
                .andReturn().getResponse();
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        return response;
    }

    JsonNode json(String path, String... roles) throws Exception {
        MockHttpServletResponse response = call(path, roles);
        assertThat(response.getStatus()).as(path).isEqualTo(200);
        return codec.mapper().readTree(response.getContentAsString());
    }

    /** The problem of a refusal, after checking its status, its code and that it can be shown to a person. */
    JsonNode problem(int status, String code, String path, String... roles) throws Exception {
        MockHttpServletResponse response = call(path, roles);
        assertThat(response.getStatus()).as(path).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        JsonNode problem = codec.mapper().readTree(response.getContentAsString());
        assertThat(problem.path("type").asString()).isEqualTo("https://yawar.ec/problems/" + code);
        assertThat(problem.path("status").asInt()).isEqualTo(status);
        assertThat(problem.path("title").asString()).isNotBlank();
        assertThat(problem.path("detail").asString()).isNotBlank();
        assertThat(problem.path("instance").asString()).isEqualTo((BASE + path).replaceAll("\\?.*", ""));
        return problem;
    }
}
