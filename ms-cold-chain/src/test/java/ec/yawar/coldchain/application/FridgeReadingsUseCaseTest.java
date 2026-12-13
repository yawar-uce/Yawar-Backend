package ec.yawar.coldchain.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.coldchain.application.FridgeErrors.FridgeNotFoundException;
import ec.yawar.coldchain.application.FridgeReadingsUseCase.InvalidReadingsQueryException;
import ec.yawar.coldchain.application.FridgeReadingsUseCase.Period;
import ec.yawar.coldchain.domain.Component;
import ec.yawar.coldchain.domain.Fridge;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

class FridgeReadingsUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");
    private final FridgeRepository fridges = mock(FridgeRepository.class);
    private final ReadingQueries queries = mock(ReadingQueries.class);
    private final FridgeReadingsUseCase useCase = new FridgeReadingsUseCase(fridges, queries,
            Clock.fixed(NOW, ZoneOffset.UTC));
    private final UUID id = UUID.randomUUID();

    private void fridgeExists() {
        when(fridges.find(id)).thenReturn(Optional.of(Fridge.register("F", UUID.randomUUID(), Component.PLASMA,
                null, null)));
    }

    @Test
    void withoutBoundsThePeriodIsTheLastHour() {
        assertThat(useCase.period(null, null)).isEqualTo(new Period(NOW.minus(Duration.ofHours(1)), NOW));
        assertThat(useCase.period(null, NOW.minusSeconds(100)).from()).isEqualTo(NOW.minusSeconds(100 + 3600));
        assertThat(useCase.period(NOW.minusSeconds(60), null)).isEqualTo(new Period(NOW.minusSeconds(60), NOW));
    }

    @Test
    void thePeriodMustBeNonEmpty() {
        assertThatThrownBy(() -> useCase.period(NOW, NOW)).isInstanceOfSatisfying(InvalidReadingsQueryException.class,
                e -> assertThat(e.field()).isEqualTo("from"));
        assertThatThrownBy(() -> useCase.period(NOW, NOW.minusSeconds(1)))
                .isInstanceOf(InvalidReadingsQueryException.class);
    }

    @Test
    void rawReadingsAreLimitedToADay() {
        fridgeExists();

        useCase.raw(id, NOW.minus(Duration.ofHours(24)), NOW, 0, 50);
        verify(queries).raw(eq(id), ArgumentMatchers.any(), ArgumentMatchers.any(), eq(0), eq(50));
        assertThatThrownBy(() -> useCase.raw(id, NOW.minus(Duration.ofHours(24)).minusSeconds(1), NOW, 0, 50))
                .isInstanceOfSatisfying(InvalidReadingsQueryException.class,
                        e -> assertThat(e.field()).isEqualTo("to"));
    }

    @Test
    void theAggregateIsLimitedToThirtyOneDays() {
        fridgeExists();

        useCase.fiveMinute(id, NOW.minus(Duration.ofDays(31)), NOW, 0, 50);
        assertThatThrownBy(() -> useCase.fiveMinute(id, NOW.minus(Duration.ofDays(31)).minusSeconds(1), NOW, 0, 50))
                .isInstanceOf(InvalidReadingsQueryException.class);
    }

    @Test
    void thePageSizeIsCappedAtFifty() {
        fridgeExists();

        useCase.raw(id, NOW.minusSeconds(60), NOW, 2, 500);

        verify(queries).raw(eq(id), ArgumentMatchers.any(), ArgumentMatchers.any(), eq(2), eq(50));
    }

    @Test
    void anUnknownFridgeIsNotFoundAndNothingIsRead() {
        when(fridges.find(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.raw(id, NOW.minusSeconds(60), NOW, 0, 10))
                .isInstanceOf(FridgeNotFoundException.class);
        assertThatThrownBy(() -> useCase.fiveMinute(id, NOW.minusSeconds(60), NOW, 0, 10))
                .isInstanceOf(FridgeNotFoundException.class);
        verify(queries, never()).raw(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(), anyInt(),
                anyInt());
    }
}
