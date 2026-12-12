package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Behaviour of GET of the donation points API: who sees which point, the end of a drive, pagination, bad input. */
class PointsReadApiIT extends AbstractAppointmentsIT {

    private static final String LEAK = "LEAK-7f3a";

    @Test
    void aDonorGets404ForAClosedOrExpiredPointWhileStaffGets200() throws Exception {
        Created closed = create(fixedBody("Cerrado"));
        putAsStaff(closed, edit(fixedBody("Cerrado"), "CLOSED")).andExpect(status().isOk());
        // A drive that already ended cannot be created: it is created while running (validTo = today) and the
        // clock then moves three days on.
        Created expired = create(driveBody("Vencido", TODAY.minusDays(3), TODAY));
        Created open = create(fixedBody("Abierto"));
        moveClockTo(NOW.plus(Duration.ofDays(3)));

        for (Created gone : new Created[] {closed, expired}) {
            expectProblem(one(gone.id(), donor()), 404, "point-not-found");
            one(gone.id(), recruitment()).andExpect(status().isOk());
            one(gone.id(), administrator()).andExpect(status().isOk());
        }
        one(expired.id(), recruitment()).andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.validTo").value(TODAY.toString()));
        one(open.id(), donor()).andExpect(status().isOk());
        // Neither shows in the list, for anybody.
        list(donor()).andExpect(jsonPath("$.items[*].name").value(contains("Abierto")));
        list(recruitment()).andExpect(jsonPath("$.items[*].name").value(contains("Abierto")));
    }

    @Test
    void anUnknownPointAnswers404ForEveryone() throws Exception {
        expectProblem(one(UUID.randomUUID(), donor()), 404, "point-not-found");
        expectProblem(one(UUID.randomUUID(), recruitment()), 404, "point-not-found");
    }

    @Test
    void aDriveIsListedThroughItsLastLocalDayAndNotAfterMidnightInGuayaquil() throws Exception {
        create(driveBody("Campus UCE", TODAY.minusDays(1), TODAY));

        // 23:59:59 on 2090-03-04 in America/Guayaquil (UTC-5) is 04:59:59Z on the 5th: still its last day.
        moveClockTo(Instant.parse("2090-03-05T04:59:59Z"));
        list(donor()).andExpect(jsonPath("$.items[*].name").value(contains("Campus UCE")));

        // One second later it is the 5th in Ecuador: the drive is over.
        moveClockTo(Instant.parse("2090-03-05T05:00:00Z"));
        list(donor()).andExpect(jsonPath("$.items", empty()));
    }

    @Test
    void aFixedPointIsAlwaysListedWhateverTheDate() throws Exception {
        create(fixedBody("Cruz Roja Quito"));

        moveClockTo(Instant.parse("2091-12-31T23:59:59Z"));
        list(donor()).andExpect(jsonPath("$.items[*].name").value(contains("Cruz Roja Quito")));
    }

    @Test
    void listIsPagedByNameWithHasNext() throws Exception {
        create(fixedBody("C punto"));
        create(fixedBody("A punto"));
        create(fixedBody("B punto"));

        list(donor(), "?size=2")
                .andExpect(jsonPath("$.items[*].name").value(contains("A punto", "B punto")))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.hasNext").value(true));
        list(donor(), "?page=1&size=2")
                .andExpect(jsonPath("$.items[*].name").value(contains("C punto")))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.hasNext").value(false));
        // Exactly one full page: no next page.
        list(donor(), "?size=3").andExpect(jsonPath("$.items", hasSize(3))).andExpect(jsonPath("$.hasNext").value(false));
        // Past the end: empty, no next.
        list(donor(), "?page=9&size=2").andExpect(jsonPath("$.items", empty()))
                .andExpect(jsonPath("$.hasNext").value(false));
        // Defaults: page 0, 20 per page.
        list(donor()).andExpect(jsonPath("$.size").value(20)).andExpect(jsonPath("$.items", hasSize(3)));
    }

    @Test
    void aPageOfFiftyIsAllowed() throws Exception {
        create(fixedBody("Cruz Roja Quito"));

        list(donor(), "?size=50").andExpect(status().isOk()).andExpect(jsonPath("$.size").value(50));
    }

    @ParameterizedTest
    @ValueSource(strings = {"?size=51", "?size=0", "?size=-1", "?page=-1", "?page=10001", "?size=abc", "?page=1.5"})
    void listWithABadPageOrSizeAnswers400NamingTheParameter(String query) throws Exception {
        String answer = expectProblem(list(donor(), query), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", hasSize(1)))
                .andReturn().getResponse().getContentAsString();

        assertThat(answer).contains(query.contains("size") ? "\"size\"" : "\"page\"");
    }

    @Test
    void getWithAnIdThatIsNotAUuidAnswers400AndOnlyTheInstanceMentionsTheRequestedPath() throws Exception {
        var result = expectProblem(mvc.perform(get(POINTS + "/" + LEAK).with(donor())), 400, "invalid-request")
                .andExpect(jsonPath("$.fields[0]").value("id")).andReturn();

        // RFC 9457: "instance" is the request path (Spring fills it in); nothing else carries the value.
        var problem = JSON.readTree(result.getResponse().getContentAsString());
        assertThat(problem.get("instance").asString()).isEqualTo(POINTS + "/" + LEAK);
        ((tools.jackson.databind.node.ObjectNode) problem).remove("instance");
        assertThat(problem.toString()).doesNotContain(LEAK);
    }
}
