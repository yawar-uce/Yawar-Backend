package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/** The delivery log of the staff: how each message ended, and never where it went. */
class DeliveriesIT extends ApiIT {

    private static final String LOG = BASE + "/deliveries";

    private final UUID donor = UUID.randomUUID();

    @AfterEach
    void nothingIsLeftForTheSender() {
        jdbc.sql("DELETE FROM delivery WHERE donor_id = ?").param(donor).update();
    }

    @Test
    void theNewestFirstWithEverythingButTheAddress() throws Exception {
        delivery("EMAIL", "SENT", "2027-01-02T10:00:00Z", null);
        delivery("TELEGRAM", "FAILED", "2027-01-03T10:00:00Z", "BLOCKED");
        delivery("EMAIL", "PENDING", "2027-01-04T10:00:00Z", "TIMEOUT");

        JsonNode page = json(200, mine(), as("administrator"));

        assertThat(statuses(page)).containsExactly("PENDING", "FAILED", "SENT");
        assertThat(page.path("totalItems").asLong()).isEqualTo(3);
        JsonNode pending = page.at("/items/0");
        assertThat(pending.propertyNames()).containsExactlyInAnyOrder("id", "notificationId", "donorId", "kind",
                "channel", "status", "attempts", "errorCode", "createdAt", "nextAttemptAt", "sentAt");
        assertThat(pending.path("donorId").asString()).isEqualTo(donor.toString());
        assertThat(pending.path("kind").asString()).isEqualTo("DONATION_THANKS");
        assertThat(pending.path("errorCode").asString()).isEqualTo("TIMEOUT");
        assertThat(pending.path("nextAttemptAt").asString()).isNotBlank();
        assertThat(page.at("/items/2/sentAt").asString()).isNotBlank();
        assertThat(page.at("/items/2/nextAttemptAt").isNull()).isTrue();
    }

    @Test
    void theFiltersCombine() throws Exception {
        delivery("EMAIL", "SENT", "2027-01-02T10:00:00Z", null);
        delivery("TELEGRAM", "SENT", "2027-01-02T10:00:00Z", null);
        delivery("TELEGRAM", "FAILED", "2027-01-02T10:00:00Z", "TIMEOUT");

        assertThat(json(200, mine().param("status", "SENT"), as("auditor")).path("totalItems").asLong()).isEqualTo(2);
        assertThat(json(200, mine().param("channel", "TELEGRAM"), as("auditor")).path("totalItems").asLong())
                .isEqualTo(2);
        assertThat(json(200, mine().param("status", "SENT").param("channel", "TELEGRAM"), as("auditor"))
                .path("totalItems").asLong()).isEqualTo(1);
    }

    /** The days are those of Ecuador, five hours behind UTC, both included. */
    @Test
    void theDatesAreLocalAndIncluded() throws Exception {
        delivery("EMAIL", "SENT", "2027-01-02T04:59:59Z", null);
        delivery("EMAIL", "FAILED", "2027-01-02T05:00:00Z", "TIMEOUT");
        delivery("TELEGRAM", "FAILED", "2027-01-03T04:59:59Z", "TIMEOUT");
        delivery("TELEGRAM", "SENT", "2027-01-03T05:00:00Z", null);

        assertThat(statuses(json(200, mine().param("from", "2027-01-02").param("to", "2027-01-02"),
                as("administrator")))).containsExactly("FAILED", "FAILED");
        assertThat(statuses(json(200, mine().param("from", "2027-01-03"), as("administrator"))))
                .containsExactly("SENT");
        assertThat(statuses(json(200, mine().param("to", "2027-01-01"), as("administrator")))).containsExactly("SENT");
    }

    @Test
    void theDatesTheOtherWayRoundAreRefused() throws Exception {
        JsonNode problem = problem(400, "invalid-request",
                get(LOG).param("from", "2027-01-03").param("to", "2027-01-02"), as("administrator"));

        assertThat(problem.path("code").asString()).isEqualTo("date-range-inverted");
        assertThat(problem.path("fields").valueStream().map(JsonNode::asString)).containsExactly("from", "to");
    }

    @Test
    void thePagesDoNotRepeat() throws Exception {
        for (int i = 0; i < 5; i++) {
            delivery("EMAIL", "SENT", "2027-01-02T10:00:00Z", null);
        }
        List<String> all = ids(json(200, mine(), as("administrator")));

        JsonNode second = json(200, mine().param("page", "1").param("size", "2"), as("administrator"));
        assertThat(ids(second)).isEqualTo(all.subList(2, 4));
        assertThat(second.path("totalPages").asInt()).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"status=OPEN", "channel=PUSH", "donorId=x", "from=yesterday", "to=2027-13-01", "page=-1",
        "size=51"})
    void aWrongFilterIsNamed(String query) throws Exception {
        assertThat(problem(400, "invalid-request", get(LOG + "?" + query), as("administrator")).at("/fields/0")
                .asString()).isEqualTo(query.substring(0, query.indexOf('=')));
    }

    @Test
    void onlyTheAdministratorAndTheAuditorReadIt() throws Exception {
        for (String role : List.of("donor", "recruitment", "logistics", "hospital", "agent")) {
            assertThat(call(get(LOG), as(role)).getStatus()).as(role).isEqualTo(403);
        }
        assertThat(call(get(LOG), null).getStatus()).isEqualTo(401);
        assertThat(call(get(LOG), as("auditor")).getHeader("Cache-Control")).contains("no-store");
    }

    private MockHttpServletRequestBuilder mine() {
        return get(LOG).param("donorId", donor.toString());
    }

    private static List<String> statuses(JsonNode page) {
        return page.path("items").valueStream().map(i -> i.path("status").asString()).toList();
    }

    private static List<String> ids(JsonNode page) {
        return page.path("items").valueStream().map(i -> i.path("id").asString()).toList();
    }

    private void delivery(String channel, String status, String createdAt, String error) {
        jdbc.sql("""
                INSERT INTO delivery (id, source, notification_id, donor_id, kind, channel, status, attempts, error_code,
                                      created_at, next_attempt_at, sent_at)
                VALUES (:id, :source, :notification, :donor, 'DONATION_THANKS', :channel, :status, 1, :error,
                        CAST(:at AS timestamptz), CASE WHEN :status = 'PENDING' THEN now() + interval '1 day' END,
                        CASE WHEN :status = 'SENT' THEN now() END)""")
                .param("id", UUID.randomUUID()).param("source", UUID.randomUUID().toString())
                .param("notification", UUID.randomUUID()).param("donor", donor).param("channel", channel)
                .param("status", status).param("error", error).param("at", createdAt).update();
    }
}
