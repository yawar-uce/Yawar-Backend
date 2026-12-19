package ec.yawar.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.inventory.domain.StockThresholds.InvalidThresholdsException;
import ec.yawar.inventory.domain.StockThresholds.Rule;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** RF-23 / HU-22: minimum stock by blood type and site. */
class StockThresholdsTest {

    private static final UUID QUITO = UUID.randomUUID();
    private static final UUID CUENCA = UUID.randomUUID();

    private static final StockThresholds THRESHOLDS = new StockThresholds(5, List.of(
            new Rule(null, BloodType.O_NEG, 10),
            new Rule(QUITO, BloodType.O_NEG, 20),
            new Rule(CUENCA, BloodType.AB_POS, 0)), 3);

    @Test
    void theMostSpecificRuleWins() {
        assertThat(THRESHOLDS.minimumFor(QUITO, BloodType.O_NEG)).isEqualTo(20);
        assertThat(THRESHOLDS.minimumFor(CUENCA, BloodType.O_NEG)).isEqualTo(10);
        assertThat(THRESHOLDS.minimumFor(CUENCA, BloodType.AB_POS)).isZero();
        assertThat(THRESHOLDS.minimumFor(QUITO, BloodType.AB_POS)).isEqualTo(5);
        assertThat(THRESHOLDS.minimumFor(QUITO, BloodType.A_POS)).isEqualTo(5);
    }

    @Test
    void stockIsCriticalBelowTheMinimumAndNotAtIt() {
        // HU-22: with a minimum of 10, 9 units are critical and 10 are not.
        assertThat(THRESHOLDS.isCritical(CUENCA, BloodType.O_NEG, 9)).isTrue();
        assertThat(THRESHOLDS.isCritical(CUENCA, BloodType.O_NEG, 10)).isFalse();
        assertThat(THRESHOLDS.isCritical(CUENCA, BloodType.AB_POS, 0)).isFalse();
    }

    @Test
    void twoRulesForTheSameBankAndTypeAreRefused() {
        assertThatThrownBy(() -> new StockThresholds(5,
                List.of(new Rule(QUITO, BloodType.O_NEG, 1), new Rule(QUITO, BloodType.O_NEG, 2)), 0))
                .isInstanceOf(InvalidThresholdsException.class);
        assertThatThrownBy(() -> new StockThresholds(5,
                List.of(new Rule(null, BloodType.O_NEG, 1), new Rule(null, BloodType.O_NEG, 2)), 0))
                .isInstanceOf(InvalidThresholdsException.class);
    }

    @Test
    void aMinimumOutOfRangeIsRefused() {
        assertThatThrownBy(() -> new StockThresholds(-1, List.of(), 0))
                .isInstanceOf(InvalidThresholdsException.class);
        assertThatThrownBy(() -> new Rule(null, BloodType.O_NEG, StockThresholds.MAX_MINIMUM + 1))
                .isInstanceOf(InvalidThresholdsException.class);
    }

    @Test
    void theRulesAreCopied() {
        assertThatThrownBy(() -> THRESHOLDS.rules().add(new Rule(null, BloodType.B_POS, 1)))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
