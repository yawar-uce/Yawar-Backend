package ec.yawar.traceability.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

class CanonicalJsonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void theOrderOfTheMembersAndTheSpacesDoNotMatter() {
        assertThat(canonical("{ \"b\" : [ 2 , 1 ], \"a\" : { \"d\":null, \"c\":true } }"))
                .isEqualTo(canonical("{\"a\":{\"c\":true,\"d\":null},\"b\":[2,1]}"))
                .isEqualTo("{\"a\":{\"c\":true,\"d\":null},\"b\":[2,1]}");
    }

    @ParameterizedTest
    @CsvSource({"5,5", "-0,0", "4.50,4.5", "2.0,2", "12345678901234567890,12345678901234567890"})
    void aNumberHasOneForm(String written, String expected) {
        assertThat(canonical(written)).isEqualTo(expected);
    }

    @Test
    void onlyWhatJsonNeedsIsEscaped() {
        assertThat(canonical("\"ñ \\u00e1 \\/ \\\" \\\\ \\n \\u0000 \\u001F\""))
                .isEqualTo("\"ñ á / \\\" \\\\ \\n \\u0000 \\u001f\"");
        assertThat(canonical("\"\\ud800\"")).as("a lone surrogate has no UTF-8 form").isEqualTo("\"\\ud800\"");
        assertThat(canonical("\"\\ud83e\\ude78\"")).isEqualTo("\"\uD83E\uDE78\"");
    }

    @Test
    void userIdIsRemovedAtAnyDepth() {
        assertThat(canonical("{\"donorId\":\"d\",\"userId\":\"u\",\"in\":[{\"userId\":{\"x\":1},\"k\":1}],\"userid\":\"u\"}"))
                .isEqualTo("{\"donorId\":\"d\",\"in\":[{\"k\":1}]}");
    }

    private static String canonical(String json) {
        return CanonicalJson.withoutUserId(JSON.readTree(json));
    }
}
