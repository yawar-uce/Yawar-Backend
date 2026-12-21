package ec.yawar.distribution.interfaces.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

class ETagsTest {

    @Test
    void theETagIsTheQuotedVersionAndIfMatchReadsItBack() {
        assertThat(ETags.of(7)).isEqualTo("\"7\"");
        assertThat(ETags.required("\"7\"")).hasValue(7);
        assertThat(ETags.required("  \"0\" ")).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"*", "W/\"3\"", "\"3\", \"4\"", "3", "\"\"", "\"-1\"", "\"abc\"",
            "\"99999999999999999999999\""})
    void anythingElseMatchesNoVersion(String header) {
        assertThat(ETags.required(header)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void aBlankHeaderIsAMissingHeader(String header) {
        assertPreconditionRequired(header);
    }

    @Test
    void aMissingHeaderAnswers428() {
        assertPreconditionRequired(null);
    }

    private static void assertPreconditionRequired(String header) {
        assertThatThrownBy(() -> ETags.required(header)).isInstanceOfSatisfying(ErrorResponseException.class, e -> {
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_REQUIRED);
            assertThat(e.getBody().getType().toString()).endsWith("/if-match-required");
        });
    }
}
