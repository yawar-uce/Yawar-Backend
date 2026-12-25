package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ec.yawar.analytics.application.ingest.StoreRejectedException;
import ec.yawar.analytics.application.ingest.StoreUnavailableException;
import ec.yawar.analytics.domain.event.StoredEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class ClickHouseEventStoreTest {

    private static final Instant AT = Instant.parse("2090-03-04T15:00:00Z");

    private final ClickHouse clickHouse = mock(ClickHouse.class);
    private final ClickHouseEventStore store = new ClickHouseEventStore(clickHouse, JsonMapper.builder().build(),
            Clock.fixed(AT, ZoneOffset.UTC));

    /** Cannot parse text, a date, a number or a UUID; type mismatch; out of bound; incorrect data; too large. */
    @ParameterizedTest
    @ValueSource(ints = {6, 26, 27, 38, 41, 53, 69, 70, 72, 117, 131, 376})
    void aCodeThatBlamesTheDataMeansTheEventsAreRefused(int code) {
        doThrow(new ClickHouseQueryException(code, "wrong data")).when(clickHouse).insert(eq("events"), any());

        assertThatThrownBy(() -> store.store(List.of(event(AT)))).isInstanceOf(StoreRejectedException.class);
    }

    /** Unknown table, too many parts, not enough space, unknown column, syntax: nothing the events can be blamed for. */
    @ParameterizedTest
    @ValueSource(ints = {60, 252, 243, 16, 62, 1000})
    void anyOtherRefusalMeansNotNow(int code) {
        doThrow(new ClickHouseQueryException(code, "something else")).when(clickHouse).insert(eq("events"), any());

        assertThatThrownBy(() -> store.store(List.of(event(AT)))).isInstanceOf(StoreUnavailableException.class);
    }

    @Test
    void clickHouseNotAnsweringMeansNotNow() {
        doThrow(new ClickHouseUnavailableException("no answer", null)).when(clickHouse).insert(eq("events"), any());

        assertThatThrownBy(() -> store.store(List.of(event(AT)))).isInstanceOf(StoreUnavailableException.class);
    }

    @Test
    void thereIsOneInsertPerMonthOfTheBatch() {
        assertThatCode(() -> store.store(List.of(event(AT), event(AT.plusSeconds(60)),
                event(Instant.parse("2090-04-01T00:00:00Z")), event(Instant.parse("2090-03-31T23:59:59.999Z")))))
                .doesNotThrowAnyException();

        verify(clickHouse, times(2)).insert(eq("events"), any());
    }

    private static StoredEvent event(Instant at) {
        return new StoredEvent(UUID.randomUUID(), "inventory.unit.expired", "ms-inventory", "u-1", 1, at, 1, "corr-1",
                true, Map.of("unitId", "u-1"));
    }
}
