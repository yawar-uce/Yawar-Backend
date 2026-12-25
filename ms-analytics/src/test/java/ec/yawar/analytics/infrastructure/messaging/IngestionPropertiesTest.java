package ec.yawar.analytics.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class IngestionPropertiesTest {

    /** A batch without a bound, or a wait that never ends or never happens, is a mistake in the configuration. */
    @ParameterizedTest
    @CsvSource({
        "0, PT1S, PT5S, PT5S",
        "-1, PT1S, PT5S, PT5S",
        "10001, PT1S, PT5S, PT5S",
        "500, PT0S, PT5S, PT5S",
        "500, PT-1S, PT5S, PT5S",
        "500, PT1S, PT-1S, PT5S",
        "500, PT1S, PT5S, PT0S",
        "500, PT1S, PT5S, PT-1S",
    })
    void valuesThatMakeNoSenseStopTheService(int batchSize, Duration batchWait, Duration retryDelay, Duration confirm) {
        assertThatThrownBy(() -> new IngestionProperties(batchSize, batchWait, retryDelay, confirm))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("yawar.analytics.ingestion");
    }
}
