package ec.yawar.traceability;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.traceability.domain.ledger.DomainEvent;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** {@code /events}, {@code /events/export} and {@code /integrity}. */
@TestPropertySource(properties = {"yawar.traceability.integrity.batch-size=3", "yawar.traceability.export.batch-size=2"})
class LedgerApiIT extends ApiIT {

    private static final String UNIT = UUID.randomUUID().toString();

    @BeforeEach
    void fiveEvents() {
        emptyTheLedger();
        // Ecuador is UTC-5: the 20th of December ends there at 05:00Z of the 21st.
        write("inventory.unit.registered", UNIT, "2026-12-20T05:00:00Z", "{\"unitId\":\"" + UNIT + "\"}");
        write("inventory.unit.available", UNIT, "2026-12-21T04:59:59Z", "{\"a\":1}");
        write("inventory.unit.registered", "other", "2026-12-21T05:00:00Z", "{\"text\":\"a, \\\"b\\\"\"}");
        write("=cmd|' /C calc'!A0", "@evil", "2026-12-19T12:00:00Z", "[]");
        write("donors.donor.registered", "-1+1", "2026-12-22T12:00:00Z", "{}");
    }

    // --- roles ----------------------------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"auditor,200", "administrator,200", "logistics,403", "donor,403", "recruitment,403", "hospital,403",
            "agent,403"})
    void eachRole(String role, int status) throws Exception {
        assertThat(call("/events", role).getStatus()).isEqualTo(status);
        assertThat(call("/events/export?from=2026-12-01&to=2026-12-31", role).getStatus()).isEqualTo(status);
        assertThat(call("/integrity", role).getStatus()).isEqualTo(status);
    }

    @ParameterizedTest
    @CsvSource({"/events", "/events/export?from=2026-12-01&to=2026-12-31", "/integrity"})
    void withoutATokenNothingIsAnswered(String path) throws Exception {
        assertThat(call(path).getStatus()).isEqualTo(401);
    }

    // --- events ---------------------------------------------------------------------------------------------------

    @Test
    void theLastOneRecordedComesFirstWithItsHash() throws Exception {
        JsonNode page = json("/events?size=2", "auditor");

        assertThat(positions(page)).containsExactly(5, 4);
        assertThat(page.path("totalItems").asInt()).isEqualTo(5);
        assertThat(page.path("totalPages").asInt()).isEqualTo(3);
        assertThat(positions(json("/events?size=2&page=2", "auditor"))).containsExactly(1);
        JsonNode event = json("/events?aggregateId=other", "auditor").at("/items/0");
        assertThat(event.path("eventType").asString()).isEqualTo("inventory.unit.registered");
        assertThat(event.path("aggregateVersion").asInt()).isEqualTo(1);
        assertThat(event.path("occurredAt").asString()).isEqualTo("2026-12-21T05:00:00Z");
        assertThat(event.path("producer").asString()).isEqualTo("ms-test");
        assertThat(event.path("correlationId").asString()).isEqualTo("corr-1");
        assertThat(event.at("/payload/text").asString()).isEqualTo("a, \"b\"");
        assertThat(event.path("hash").asString()).isEqualTo(rows().get(2).hash());
        assertThat(event.path("previousHash").asString()).isEqualTo(rows().get(1).hash());
        assertThat(event.path("recordedAt").asString()).isNotBlank();
        assertThat(event.path("eventId").asString()).isNotBlank();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"eventType=inventory.unit.registered|3,1", "aggregateId=UNIT|2,1",
            "aggregateId=UNIT&eventType=inventory.unit.available|2", "from=2026-12-20&to=2026-12-20|2,1",
            "from=2026-12-21|5,3", "to=2026-12-19|4", "eventType=nothing|"})
    void theFiltersCombineAndTheDatesAreThoseOfEcuador(String filter, String expected) throws Exception {
        List<Integer> positions = positions(json("/events?" + filter.replace("UNIT", UNIT), "auditor"));

        assertThat(positions.stream().map(String::valueOf).toList())
                .isEqualTo(expected == null ? List.of() : List.of(expected.split(",")));
    }

    @ParameterizedTest
    @CsvSource({"/events?size=51,size", "/events?page=-1,page", "/events?from=yesterday,from",
            "/integrity?fromPosition=0,fromPosition", "/integrity?fromPosition=x,fromPosition"})
    void aBadParameterIsNamed(String path, String field) throws Exception {
        assertThat(problem(400, "invalid-request", path, "auditor").at("/fields/0").asString()).isEqualTo(field);
    }

    @Test
    void aFilterThatIsTooLongIsRefused() throws Exception {
        problem(400, "invalid-request", "/events?eventType=" + "x".repeat(121), "auditor");
        problem(400, "invalid-request", "/events?aggregateId=" + "x".repeat(201), "auditor");
    }

    // --- export ---------------------------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"/events/export,date-range-required", "/events/export?from=2026-12-01,date-range-required",
            "/events/export?to=2026-12-01,date-range-required",
            "/events/export?from=2026-12-02&to=2026-12-01,date-range-inverted",
            "/events/export?from=2026-12-01&to=2027-01-01,date-range-too-long",
            "/events?from=2026-12-02&to=2026-12-01,date-range-inverted"})
    void theRangeOfDatesIsChecked(String path, String code) throws Exception {
        JsonNode problem = problem(400, "invalid-request", path, "auditor");

        assertThat(problem.path("code").asString()).isEqualTo(code);
        assertThat(problem.path("fields").valueStream().map(JsonNode::asString).toList()).containsExactly("from", "to");
    }

    @Test
    void theFileHasEveryEventOfTheRangeTheOldestFirst() throws Exception {
        MockHttpServletResponse file = call("/events/export?from=2026-12-01&to=2026-12-31", "auditor");

        assertThat(file.getStatus()).isEqualTo(200);
        assertThat(file.getContentType()).startsWith("text/csv").containsIgnoringCase("utf-8");
        assertThat(file.getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"yawar-events-2026-12-01-2026-12-31.csv\"");
        assertThat(file.getHeader("Cache-Control")).isEqualTo("no-store");
        List<String> lines = file.getContentAsString().lines().toList();
        assertThat(lines.getFirst()).isEqualTo("\"position\",\"eventId\",\"eventType\",\"aggregateId\","
                + "\"aggregateVersion\",\"occurredAt\",\"recordedAt\",\"producer\",\"correlationId\",\"payload\","
                + "\"previousHash\",\"hash\"");
        assertThat(lines.stream().skip(1).map(line -> line.substring(1, 2)).toList())
                .containsExactly("4", "1", "2", "3", "5");
        assertThat(lines.get(4)).contains(",\"{\"\"text\"\":\"\"a, \\\"\"b\\\"\"\"\"}\",")
                .endsWith(",\"" + rows().get(1).hash() + "\",\"" + rows().get(2).hash() + "\"");
    }

    @Test
    void aSpreadsheetRunsNothingOfTheFile() throws Exception {
        List<String> lines = call("/events/export?from=2026-12-19&to=2026-12-22", "auditor").getContentAsString()
                .lines().toList();

        assertThat(lines.get(1)).contains(",\"'=cmd|' /C calc'!A0\",\"'@evil\",");
        assertThat(lines.get(5)).contains(",\"'-1+1\",");
        assertThat(lines).noneMatch(line -> line.matches(".*(^|,)\"[=+\\-@\\t\\r].*"));
    }

    @Test
    void theFileOnlyHasWhatTheFiltersSay() throws Exception {
        assertThat(call("/events/export?from=2026-12-20&to=2026-12-20&eventType=inventory.unit.available", "auditor")
                .getContentAsString().lines()).hasSize(2);
        assertThat(call("/events/export?from=2020-01-01&to=2020-01-31", "auditor").getContentAsString().lines())
                .as("only the header").hasSize(1);
    }

    // --- integrity ------------------------------------------------------------------------------------------------

    @Test
    void aWholeLedgerIsCheckedInBatches() throws Exception {
        JsonNode first = json("/integrity", "auditor");
        assertThat(first.path("valid").asBoolean()).isTrue();
        assertThat(first.path("finished").asBoolean()).isFalse();
        assertThat(first.path("checkedRows").asInt()).isEqualTo(3);
        assertThat(first.path("lastPosition").asInt()).isEqualTo(5);
        assertThat(first.path("nextPosition").asInt()).isEqualTo(4);
        assertThat(first.path("firstBrokenPosition").isNull()).isTrue();
        assertThat(first.path("reason").isNull()).isTrue();
        assertThat(first.path("checkedAt").asString()).isNotBlank();

        JsonNode second = json("/integrity?fromPosition=4", "auditor");
        assertThat(second.path("finished").asBoolean()).isTrue();
        assertThat(second.path("checkedRows").asInt()).isEqualTo(2);
        assertThat(second.path("nextPosition").isNull()).isTrue();

        assertThat(json("/integrity?fromPosition=99", "auditor").path("checkedRows").asInt()).isZero();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "UPDATE event_ledger SET payload = '{}' WHERE position = 2|1|2|HASH_MISMATCH",
            "DELETE FROM event_ledger WHERE position = 2|1|2|MISSING_POSITION",
            "DELETE FROM event_ledger WHERE position = 5|4|5|MISSING_POSITION",
            "DELETE FROM event_ledger WHERE position = 3|4|3|MISSING_POSITION",
            "UPDATE event_ledger SET hash = previous_hash WHERE position = 3|4|4|BROKEN_LINK",
            "UPDATE ledger_head SET hash = repeat('1', 64)|4|5|BROKEN_LINK"})
    void theFirstBrokenPositionIsNamed(String tampering, int from, int broken, String reason) throws Exception {
        withoutGuards(tampering);

        JsonNode report = json("/integrity?fromPosition=" + from, "auditor");

        assertThat(report.path("valid").asBoolean()).isFalse();
        assertThat(report.path("finished").asBoolean()).isTrue();
        assertThat(report.path("firstBrokenPosition").asInt()).isEqualTo(broken);
        assertThat(report.path("reason").asString()).isEqualTo(reason);
        assertThat(report.path("nextPosition").isNull()).isTrue();
    }

    private void write(String type, String aggregateId, String occurredAt, String payload) {
        recordEvent.record(new DomainEvent(UUID.randomUUID(), type, aggregateId, 1, Instant.parse(occurredAt),
                "ms-test", "corr-1", payload));
    }

    private static List<Integer> positions(JsonNode page) {
        return page.path("items").valueStream().map(item -> item.path("position").asInt()).toList();
    }
}
