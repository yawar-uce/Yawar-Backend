package ec.yawar.analytics.domain.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class IncomingEventTest {

    @ParameterizedTest
    @CsvSource({
        "1969-12-31T23:59:59.999Z, false",
        "1970-01-01T00:00:00Z, true",
        "2026-12-24T10:00:00Z, true",
        "2199-12-31T23:59:59.999Z, true",
        "2200-01-01T00:00:00Z, false",
        "9999-12-31T23:59:59Z, false",
        "-0001-01-01T00:00:00Z, false",
    })
    void theHistoryHoldsFrom1970ToTheEndOf2199(String occurredAt, boolean storable) {
        IncomingEvent event = new IncomingEvent(UUID.randomUUID(), "inventory.unit.expired", "ms-inventory", "u-1", 1,
                Instant.parse(occurredAt), 1, "corr-1", Map.of());

        assertThat(event.storable()).isEqualTo(storable);
    }
}
