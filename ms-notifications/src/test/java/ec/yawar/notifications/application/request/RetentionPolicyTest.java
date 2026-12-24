package ec.yawar.notifications.application.request;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The service does not start with a retention nobody gave a period to. */
class RetentionPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "P0D", "-P30D", "30", "a year"})
    void switchedOnItNeedsAPeriod(String period) {
        assertThatThrownBy(() -> new RetentionPolicy(true, period)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retention-period");
    }

    @Test
    void switchedOffItNeedsNone() {
        assertThatCode(() -> new RetentionPolicy(false, "")).doesNotThrowAnyException();
        assertThatCode(() -> new RetentionPolicy(true, "P30D")).doesNotThrowAnyException();
    }
}
