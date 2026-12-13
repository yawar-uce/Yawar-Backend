package ec.yawar.appointments.interfaces.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.ErrorResponseException;

/** The parsing of the two request headers of the appointments API. */
class AppointmentControllerHeadersTest {

    private static String typeOf(Throwable e) {
        return ((ErrorResponseException) e).getBody().getType().toString();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0b8f4a52-6f0e-4d1c-9a43-2c1e7f9d5a10", "abcdefgh", "A.b_c:d-12"})
    void aKeyOfEightToSixtyFourSafeCharactersIsAccepted(String key) {
        assertThatCode(() -> AppointmentController.requireValidKey(key)).doesNotThrowAnyException();
    }

    @Test
    void theLengthBoundsAreEightAndSixtyFour() {
        assertThatCode(() -> AppointmentController.requireValidKey("x".repeat(64))).doesNotThrowAnyException();
        assertThatCode(() -> AppointmentController.requireValidKey("x".repeat(8))).doesNotThrowAnyException();
        assertThatThrownBy(() -> AppointmentController.requireValidKey("x".repeat(65)))
                .isInstanceOf(ErrorResponseException.class);
        assertThatThrownBy(() -> AppointmentController.requireValidKey("x".repeat(7)))
                .isInstanceOf(ErrorResponseException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t"})
    void aMissingOrBlankKeyIs400KeyRequired(String key) {
        assertThatThrownBy(() -> AppointmentController.requireValidKey(key)).isInstanceOf(ErrorResponseException.class)
                .satisfies(e -> {
                    assertThat(((ErrorResponseException) e).getStatusCode().value()).isEqualTo(400);
                    assertThat(typeOf(e)).isEqualTo("https://yawar.ec/problems/idempotency-key-required");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "has space in it", "semi;colon-key", "café-key-123",
            "123456789012345678901234567890123456789012345678901234567890123AB", "line\nbreak-123"})
    void aKeyThatIsTooShortTooLongOrHasOtherCharactersIs400KeyInvalid(String key) {
        assertThatThrownBy(() -> AppointmentController.requireValidKey(key)).isInstanceOf(ErrorResponseException.class)
                .satisfies(e -> {
                    assertThat(((ErrorResponseException) e).getStatusCode().value()).isEqualTo(400);
                    assertThat(typeOf(e)).isEqualTo("https://yawar.ec/problems/idempotency-key-invalid");
                });
    }

    @Test
    void aStrongEtagGivesItsVersion() {
        assertThat(AppointmentController.expectedVersion("\"0\"")).isZero();
        assertThat(AppointmentController.expectedVersion("  \"42\" ")).isEqualTo(42);
    }

    @ParameterizedTest
    @ValueSource(strings = {"*", "W/\"3\"", "\"3\", \"4\"", "3", "\"abc\"", "\"-1\"", "\"\"", "\"9999999999999999999\""})
    void anythingElseGivesAVersionNoRowHasSoTheAnswerIs412(String header) {
        assertThat(AppointmentController.expectedVersion(header)).isEqualTo(-1);
    }
}
