package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.analytics.AbstractAnalyticsIT;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The only door to ClickHouse: parameters, rows in and out, and an exception instead of an empty answer. */
class ClickHouseIT extends AbstractAnalyticsIT {

    @Autowired ObjectMapper mapper;

    @BeforeEach
    void table() {
        clickHouse.execute("DROP TABLE IF EXISTS it_rows", Map.of());
        clickHouse.execute("CREATE TABLE it_rows (id UInt64, name String, at DateTime64(3, 'UTC')) "
                + "ENGINE = MergeTree ORDER BY id", Map.of());
    }

    @Test
    void aValueTravelsAsAParameterAndNeverAsPartOfTheStatement() {
        String hostile = "O'Neil'; DROP TABLE it_rows; --";

        List<JsonNode> rows = clickHouse.query("SELECT {n:UInt64} + 1 AS next, {s:String} AS text",
                Map.of("n", "41", "s", hostile));

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.path("next").isNumber()).as("a 64-bit number is a number, not a string").isTrue();
            assertThat(row.path("next").asLong()).isEqualTo(42);
            assertThat(row.path("text").asString()).isEqualTo(hostile);
        });
        assertThat(written()).as("the table is still there, and empty").isZero();
    }

    @Test
    void aBackslashATabAndANewLineArriveAsTheyWereSent() {
        String text = "a\\b\tc\nd \\n e\\' f\r";

        List<JsonNode> rows = new ArrayList<>();
        assertThatCode(() -> rows.addAll(clickHouse.query("SELECT {s:String} AS text, length({s:String}) AS size",
                Map.of("s", text)))).as("a text is never a wrong statement").doesNotThrowAnyException();

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).path("text").asString()).isEqualTo(text);
        assertThat(rows.get(0).path("size").asInt()).isEqualTo(text.length());
    }

    @Test
    void rowsWrittenAreReadBackWithTheirInstantsInUtc() {
        clickHouse.insert("it_rows", List.of(
                mapper.createObjectNode().put("id", 1).put("name", "día uno ñ").put("at", "2090-03-04T15:00:00.123Z"),
                mapper.createObjectNode().put("id", 2).put("name", "two\nlines \"quoted\"").put("at", "2090-03-04T10:00:00-05:00")));

        List<JsonNode> rows = clickHouse.query("SELECT id, name, at FROM it_rows ORDER BY id", Map.of());

        assertThat(rows).extracting(row -> row.path("name").asString())
                .containsExactly("día uno ñ", "two\nlines \"quoted\"");
        assertThat(rows).extracting(row -> row.path("at").asString())
                .containsExactly("2090-03-04T15:00:00.123Z", "2090-03-04T15:00:00.000Z");
    }

    @Test
    void anEmptyListWritesNothingAndAsksNothing() {
        clickHouse.insert("it_rows", List.of());

        assertThat(written()).isZero();
    }

    @Test
    void aTableNameIsNeverTakenFromOutside() {
        assertThatThrownBy(() -> clickHouse.insert("it_rows; DROP TABLE it_rows",
                List.of(mapper.createObjectNode().put("id", 1))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aWrongStatementIsAnErrorWithTheCodeOfClickHouse() {
        assertThatThrownBy(() -> clickHouse.query("SELECT * FROM no_such_table", Map.of()))
                .isInstanceOfSatisfying(ClickHouseQueryException.class, e -> assertThat(e.code()).isEqualTo(60));
    }

    @Test
    void aRowThatDoesNotFitIsAnErrorAndNothingOfThatInsertIsWritten() {
        assertThatThrownBy(() -> clickHouse.insert("it_rows", List.of(
                mapper.createObjectNode().put("id", 1).put("name", "good").put("at", "2090-03-04T15:00:00Z"),
                mapper.createObjectNode().put("id", "not a number").put("name", "bad").put("at", "2090-03-04T15:00:00Z"))))
                .isInstanceOf(ClickHouseQueryException.class);

        assertThat(written()).isZero();
    }

    @Test
    void aServerThatDoesNotAnswerIsUnavailableAndNeverAnEmptyAnswer() {
        ClickHouse nobody = new ClickHouse(new ClickHouseProperties("http://localhost:1", DATABASE, USER, PASSWORD,
                Duration.ofMillis(500), Duration.ofSeconds(1)), mapper);

        assertThatThrownBy(() -> nobody.query("SELECT 1", Map.of())).isInstanceOf(ClickHouseUnavailableException.class);
        assertThatThrownBy(() -> nobody.insert("it_rows", List.of(mapper.createObjectNode().put("id", 1))))
                .isInstanceOf(ClickHouseUnavailableException.class);
        assertThat(nobody.ping()).isFalse();
    }

    @Test
    void aRefusedAccountIsUnavailableAndTheMessageDoesNotSayThePassword() {
        String wrong = "wrong-" + PASSWORD;
        ClickHouse stranger = new ClickHouse(new ClickHouseProperties(clickHouseUrl(), DATABASE, USER, wrong,
                Duration.ofSeconds(2), Duration.ofSeconds(5)), mapper);

        assertThatThrownBy(() -> stranger.query("SELECT 1", Map.of()))
                .isInstanceOf(ClickHouseUnavailableException.class)
                .hasMessageNotContaining(wrong).hasMessageNotContaining(PASSWORD);
        assertThat(stranger.ping()).isFalse();
        assertThat(clickHouse.ping()).isTrue();
    }

    @Test
    void theDefaultAccountCannotComeInFromOutside() {
        ClickHouse anonymous = new ClickHouse(new ClickHouseProperties(clickHouseUrl(), "default", "default", "",
                Duration.ofSeconds(2), Duration.ofSeconds(5)), mapper);

        assertThat(clickHouse.ping()).as("the account of the service").isTrue();
        assertThat(anonymous.ping()).as("the default account").isFalse();
    }

    private long written() {
        List<JsonNode> count = clickHouse.query("SELECT count() AS n FROM it_rows", Map.of());
        assertThat(count).hasSize(1);
        return count.get(0).path("n").asLong();
    }
}
