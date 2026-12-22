package ec.yawar.coldchain.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FridgeTest {

    private final UUID location = UUID.randomUUID();

    @ParameterizedTest
    @EnumSource(Component.class)
    void everyComponentHasAValidDefaultRange(Component component) {
        TemperatureRange range = component.defaultRange();

        assertThat(range.min()).isLessThan(range.max());
        assertThat(range.min()).isGreaterThanOrEqualTo(TemperatureRange.LOWEST);
        assertThat(range.max()).isLessThanOrEqualTo(TemperatureRange.HIGHEST);
    }

    @Test
    void redCellsAreKeptBetweenTwoAndSixDegrees() {
        assertThat(Component.RED_CELLS.defaultRange()).isEqualTo(TemperatureRange.of(2, 6));
    }

    @Test
    void withoutARangeAFridgeTakesTheOneOfItsComponent() {
        Fridge fridge = Fridge.register("Plasma 2", location, Component.PLASMA, null, null);

        assertThat(fridge.range()).isEqualTo(Component.PLASMA.defaultRange());
    }

    @Test
    void theDefaultRangeCanBeAdjusted() {
        Fridge fridge = Fridge.register("Plasma 2", location, Component.PLASMA, -35.0, -20.0);

        assertThat(fridge.range()).isEqualTo(TemperatureRange.of(-35, -20));
    }

    @Test
    void bothEndsOrNone() {
        assertThatThrownBy(() -> Fridge.register("A", location, Component.PLASMA, -35.0, null))
                .isInstanceOf(InvalidFridgeException.class).hasMessageContaining("both ends");
        assertThatThrownBy(() -> Fridge.register("A", location, Component.PLASMA, null, -20.0))
                .isInstanceOf(InvalidFridgeException.class);
    }

    @Test
    void theRangeMustBeOrderedFiniteAndPlausible() {
        assertThatThrownBy(() -> TemperatureRange.of(6, 2)).isInstanceOf(InvalidFridgeException.class);
        assertThatThrownBy(() -> TemperatureRange.of(4, 4)).isInstanceOf(InvalidFridgeException.class);
        assertThatThrownBy(() -> TemperatureRange.of(Double.NaN, 4)).isInstanceOf(InvalidFridgeException.class);
        assertThatThrownBy(() -> TemperatureRange.of(-81, 4)).isInstanceOf(InvalidFridgeException.class);
        assertThatThrownBy(() -> TemperatureRange.of(2, 61)).isInstanceOf(InvalidFridgeException.class);
        assertThat(TemperatureRange.of(-80, 60).contains(60)).isTrue();
    }

    @Test
    void theRangeIncludesBothEnds() {
        TemperatureRange range = TemperatureRange.of(2, 6);

        assertThat(range.contains(2)).isTrue();
        assertThat(range.contains(6)).isTrue();
        assertThat(range.contains(1.99)).isFalse();
        assertThat(range.contains(6.01)).isFalse();
    }

    @Test
    void theLabelIsTrimmedAndBounded() {
        assertThat(Fridge.register("  Plasma 2  ", location, Component.PLASMA, null, null).label())
                .isEqualTo("Plasma 2");
        assertThatThrownBy(() -> Fridge.register("   ", location, Component.PLASMA, null, null))
                .isInstanceOf(InvalidFridgeException.class);
        assertThatThrownBy(() -> Fridge.register(null, location, Component.PLASMA, null, null))
                .isInstanceOf(InvalidFridgeException.class);
        assertThatThrownBy(() -> Fridge.register("x".repeat(Fridge.MAX_LABEL + 1), location, Component.PLASMA, null,
                null)).isInstanceOf(InvalidFridgeException.class);
        assertThatThrownBy(() -> Fridge.register("a\nb", location, Component.PLASMA, null, null))
                .isInstanceOf(InvalidFridgeException.class).hasMessageContaining("control");
    }

    @Test
    void sameDefinitionIgnoresTheIdAndTheCaseOfTheLabel() {
        Fridge a = Fridge.register("Plasma 2", location, Component.PLASMA, null, null);
        Fridge b = Fridge.register("PLASMA 2", location, Component.PLASMA, null, null);
        Fridge other = Fridge.register("Plasma 2", location, Component.RED_CELLS, null, null);

        assertThat(a.sameDefinitionAs(b)).isTrue();
        assertThat(a.sameDefinitionAs(other)).isFalse();
    }

    @Test
    void aFridgeIsRealUnlessItIsRegisteredAsADemonstration() {
        Fridge real = Fridge.register("Plasma 2", location, Component.PLASMA, null, null);
        Fridge demo = Fridge.register("Plasma 2", location, Component.PLASMA, null, null, true);

        assertThat(real.demo()).isFalse();
        assertThat(demo.demo()).isTrue();
        // A retry of the registration that changes the flag is another fridge, not the stored one.
        assertThat(real.sameDefinitionAs(demo)).isFalse();
    }
}
