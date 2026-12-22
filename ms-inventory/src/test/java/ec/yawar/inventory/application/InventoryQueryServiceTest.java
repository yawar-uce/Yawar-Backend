package ec.yawar.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.inventory.application.InventoryQueryService.StockLevel;
import ec.yawar.inventory.application.InventorySettings.ColdChainAction;
import ec.yawar.inventory.application.port.out.BloodUnitRepository;
import ec.yawar.inventory.application.port.out.InventoryQueries;
import ec.yawar.inventory.application.port.out.InventoryQueries.StockLine;
import ec.yawar.inventory.application.port.out.StockRepository;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.StockThresholds;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** The stock a hospital reads: every line says whether it is below its minimum (RF-23), and reading changes nothing. */
@ExtendWith(MockitoExtension.class)
class InventoryQueryServiceTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    private static final UUID QUITO = UUID.randomUUID();
    private static final UUID CUENCA = UUID.randomUUID();

    @Mock InventoryQueries queries;
    @Mock BloodUnitRepository units;
    @Mock StockRepository stock;

    InventoryQueryService service;

    @BeforeEach
    void setUp() {
        service = new InventoryQueryService(queries, units, stock,
                new InventorySettings(Duration.ofMinutes(30), ColdChainAction.QUARANTINE, Duration.ofDays(7), 100),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static StockLine line(UUID bank, BloodType type, long available) {
        return new StockLine(bank, type, Component.RBC, available, NOW.plus(Duration.ofDays(3)));
    }

    @Test
    void aLineIsCriticalWhenItIsBelowTheMinimumOfItsBankAndTypeAndNotWhenItIsAtIt() {
        StockLine belowBankRule = line(QUITO, BloodType.O_NEG, 2);
        StockLine atTypeRule = line(CUENCA, BloodType.O_NEG, 1);
        StockLine belowDefault = line(QUITO, BloodType.A_POS, 4);
        StockLine atDefault = line(QUITO, BloodType.B_POS, 5);
        when(queries.stock(QUITO, BloodType.O_NEG, Component.RBC, NOW))
                .thenReturn(List.of(belowBankRule, atTypeRule, belowDefault, atDefault));
        when(stock.loadThresholds()).thenReturn(new StockThresholds(5, List.of(
                new StockThresholds.Rule(QUITO, BloodType.O_NEG, 3),
                new StockThresholds.Rule(null, BloodType.O_NEG, 1)), 7));

        List<StockLevel> levels = service.stock(QUITO, BloodType.O_NEG, Component.RBC);

        // The order is the one of the stock (bank, blood type, component), not the one of the rules.
        assertThat(levels).containsExactlyInAnyOrder(new StockLevel(belowBankRule, true),
                new StockLevel(atTypeRule, false), new StockLevel(belowDefault, true),
                new StockLevel(atDefault, false));
    }

    @Test
    void readingTheStockOnlyReadsTheThresholds() {
        when(queries.stock(null, null, null, NOW)).thenReturn(List.of(line(QUITO, BloodType.O_NEG, 0)));
        when(stock.loadThresholds()).thenReturn(new StockThresholds(0, List.of(), 0));

        assertThat(service.stock(null, null, null)).extracting(StockLevel::critical).containsExactly(false);

        // No alert raised or cleared, nothing counted again: the query does not act on what it sees.
        verify(stock).loadThresholds();
        verify(stock).knownKeys();
        verifyNoMoreInteractions(stock);
    }

    @Test
    void aKnownStockWithoutAvailableUnitsIsAddedWithZeroOnlyWhileItIsCriticalAndAskedFor() {
        StockLine counted = line(QUITO, BloodType.O_NEG, 4);
        when(queries.stock(QUITO, null, Component.RBC, NOW)).thenReturn(List.of(counted));
        when(stock.loadThresholds()).thenReturn(new StockThresholds(2, List.of(
                new StockThresholds.Rule(null, BloodType.AB_NEG, 0)), 1));
        when(stock.knownKeys()).thenReturn(Set.of(
                new StockKey(QUITO, BloodType.O_NEG, Component.RBC),       // counted already: not twice
                new StockKey(QUITO, BloodType.A_POS, Component.RBC),       // ran out, minimum 2: listed
                new StockKey(QUITO, BloodType.AB_NEG, Component.RBC),      // ran out, minimum 0: absent
                new StockKey(CUENCA, BloodType.A_POS, Component.RBC),      // another bank than the one asked for
                new StockKey(QUITO, BloodType.B_POS, Component.PLASMA)));  // another component

        List<StockLevel> levels = service.stock(QUITO, null, Component.RBC);

        // Sorted like the query: bank, then blood type, then component.
        assertThat(levels).containsExactly(
                new StockLevel(new StockLine(QUITO, BloodType.A_POS, Component.RBC, 0, null), true),
                new StockLevel(counted, false));
    }
}
