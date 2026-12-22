package ec.yawar.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.inventory.application.port.out.InventoryEvents;
import ec.yawar.inventory.application.port.out.StockRepository;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.StockThresholds;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** RF-23 / HU-22: stock low is announced when it crosses the minimum, once per shortage. */
@ExtendWith(MockitoExtension.class)
class StockMonitorTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    private static final StockKey KEY = new StockKey(UUID.randomUUID(), BloodType.O_NEG, Component.RBC);

    @Mock StockRepository stock;
    @Mock InventoryEvents events;

    StockMonitor monitor;

    @BeforeEach
    void setUp() {
        monitor = new StockMonitor(stock, events, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void thresholds(int defaultMinimum, StockThresholds.Rule... rules) {
        when(stock.loadThresholds()).thenReturn(new StockThresholds(defaultMinimum, List.of(rules), 0));
    }

    @Test
    void belowTheMinimumTheAlertIsRaisedAndStockCriticalIsPublished() {
        thresholds(10);
        when(stock.countAvailable(KEY, NOW)).thenReturn(9L);
        when(stock.raiseAlert(KEY)).thenReturn(OptionalLong.of(1));

        monitor.evaluate(List.of(KEY));

        verify(events).stockCritical(KEY, 9, 10, 1);
        verify(stock, never()).clearAlert(any());
    }

    @Test
    void whileTheAlertStaysRaisedNothingIsPublishedAgain() {
        thresholds(10);
        when(stock.countAvailable(KEY, NOW)).thenReturn(4L);
        when(stock.raiseAlert(KEY)).thenReturn(OptionalLong.empty());

        monitor.evaluate(List.of(KEY));

        verifyNoInteractions(events);
    }

    @Test
    void atTheMinimumTheStockIsNotCriticalAndTheAlertIsCleared() {
        thresholds(10);
        when(stock.countAvailable(KEY, NOW)).thenReturn(10L);

        monitor.evaluate(List.of(KEY));

        verify(stock).clearAlert(KEY);
        verify(stock, never()).raiseAlert(any());
        verifyNoInteractions(events);
    }

    @Test
    void theRuleOfTheBankAndTypeDecidesTheMinimum() {
        thresholds(1, new StockThresholds.Rule(KEY.bankId(), BloodType.O_NEG, 30));
        when(stock.countAvailable(KEY, NOW)).thenReturn(12L);
        when(stock.raiseAlert(KEY)).thenReturn(OptionalLong.of(3));

        monitor.evaluate(List.of(KEY));

        verify(events).stockCritical(KEY, 12, 30, 3);
    }

    @Test
    void aKeyGivenSeveralTimesIsEvaluatedOnceAndNoKeysMeanNoWork() {
        thresholds(10);
        when(stock.countAvailable(KEY, NOW)).thenReturn(20L);

        monitor.evaluate(List.of(KEY, KEY, KEY));
        monitor.evaluate(List.of());

        verify(stock, times(1)).countAvailable(KEY, NOW);
        verify(stock, times(1)).loadThresholds();
    }

    @Test
    void evaluateAllLooksAtEveryKnownKey() {
        StockKey other = new StockKey(UUID.randomUUID(), BloodType.AB_POS, Component.PLASMA);
        thresholds(2);
        when(stock.knownKeys()).thenReturn(Set.of(KEY, other));
        when(stock.countAvailable(any(), any())).thenReturn(5L);

        assertThat(monitor.evaluateAll()).isEqualTo(2);

        verify(stock).clearAlert(KEY);
        verify(stock).clearAlert(other);
        verify(events, never()).stockCritical(any(), anyLong(), anyInt(), anyLong());
    }
}
