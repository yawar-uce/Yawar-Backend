package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.infrastructure.config.IndicatorsProperties;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The queries of the indicators take turns: ClickHouse never gets more of them at once than configured. */
class ClickHouseIndicatorsTest {

    private static final List<JsonNode> NO_DATA =
            List.of(JsonMapper.builder().build().readTree("{\"n\": \"0\", \"since\": \"0\", \"updated\": \"0\"}"));

    private final ClickHouse clickHouse = mock(ClickHouse.class);

    private ClickHouseIndicators indicators(int maxConcurrentReads, Duration readWait) {
        IndicatorsProperties properties = new IndicatorsProperties();
        properties.setMaxConcurrentReads(maxConcurrentReads);
        properties.setReadWait(readWait);
        return new ClickHouseIndicators(clickHouse, properties);
    }

    @Test
    void noMoreQueriesRunAtOnceThanConfigured() throws Exception {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        CountDownLatch twoRunning = new CountDownLatch(2);
        CountDownLatch everyoneAsked = new CountDownLatch(1);
        when(clickHouse.query(anyString(), any())).thenAnswer(call -> {
            most.accumulateAndGet(running.incrementAndGet(), Math::max);
            twoRunning.countDown();
            // The first ones stay inside until every other reader has had the chance to come in too.
            everyoneAsked.await(10, TimeUnit.SECONDS);
            Thread.yield();
            running.decrementAndGet();
            return NO_DATA;
        });
        ClickHouseIndicators indicators = indicators(2, Duration.ofSeconds(30));
        AtomicInteger answered = new AtomicInteger();

        try (ExecutorService readers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 40; i++) {
                readers.submit(() -> {
                    indicators.span(Dataset.REAL);
                    answered.incrementAndGet();
                });
            }
            assertThat(twoRunning.await(10, TimeUnit.SECONDS)).isTrue();
            // Give the other 38 every chance to slip in before the first two are let go.
            for (int i = 0; i < 2_000; i++) {
                Thread.yield();
            }
            everyoneAsked.countDown();
        }

        assertThat(answered).hasValue(40);
        assertThat(most).hasValue(2);
    }

    @Test
    void aQueryThatDoesNotGetItsTurnInTimeIsRefusedAndNotSent() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        AtomicInteger sent = new AtomicInteger();
        when(clickHouse.query(anyString(), any())).thenAnswer(call -> {
            sent.incrementAndGet();
            if (first.getAndSet(false)) {
                inside.countDown();
                finish.await(10, TimeUnit.SECONDS);
            }
            return NO_DATA;
        });
        // No waiting at all: a turn is free or the query is refused.
        ClickHouseIndicators indicators = indicators(1, Duration.ZERO);
        Thread slow = Thread.ofVirtual().start(() -> indicators.span(Dataset.REAL));
        assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> indicators.span(Dataset.REAL)).isInstanceOf(AnalyticsUnavailableException.class);
        assertThat(sent).as("the refused query never reached ClickHouse").hasValue(1);

        finish.countDown();
        slow.join();
        assertThat(indicators.span(Dataset.REAL)).as("the turn is free again").isEqualTo(DataSpan.nothing());
    }

    @Test
    void aQueryThatFailsGivesItsTurnBack() {
        when(clickHouse.query(anyString(), any()))
                .thenThrow(new ClickHouseUnavailableException("down", null))
                .thenThrow(new ClickHouseQueryException(241, "memory limit"))
                .thenReturn(NO_DATA);
        ClickHouseIndicators indicators = indicators(1, Duration.ZERO);

        assertThatThrownBy(() -> indicators.span(Dataset.REAL)).isInstanceOf(AnalyticsUnavailableException.class);
        assertThatThrownBy(() -> indicators.span(Dataset.REAL)).isInstanceOf(AnalyticsUnavailableException.class);
        assertThat(indicators.span(Dataset.REAL)).isEqualTo(DataSpan.nothing());
    }
}
