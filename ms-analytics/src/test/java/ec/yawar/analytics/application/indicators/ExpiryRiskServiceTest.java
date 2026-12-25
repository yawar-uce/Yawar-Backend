package ec.yawar.analytics.application.indicators;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.indicators.AvailableUnits;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.ExpiryRisk;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

class ExpiryRiskServiceTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");

    private final IndicatorsReader reader = mock(IndicatorsReader.class);

    @Test
    void eachBloodTypeAndComponentIsJudgedWithItsOwnForecast() {
        when(reader.span(Dataset.REAL)).thenReturn(new DataSpan(NOW.minusSeconds(3600), NOW));
        when(reader.availableUnits(Dataset.REAL, NOW)).thenReturn(List.of(
                new AvailableUnits("O_NEG", "RBC", List.of(NOW.plus(Duration.ofDays(1)), NOW.plus(Duration.ofDays(2)))),
                new AvailableUnits("O_NEG", "PLASMA", List.of(NOW.plus(Duration.ofDays(1)))),
                new AvailableUnits("A_POS", "RBC", List.of(NOW.plus(Duration.ofDays(30))))));
        DemandForecast forecast = (dataset, bloodType, component) -> switch (bloodType + "/" + component) {
            case "O_NEG/RBC" -> OptionalDouble.of(7.0);
            case "O_NEG/PLASMA" -> OptionalDouble.of(0.5);
            default -> OptionalDouble.empty();
        };
        ExpiryRiskService service = new ExpiryRiskService(reader, forecast, Clock.fixed(NOW, ZoneOffset.UTC),
                () -> Duration.ZERO);

        ExpiryRisk risk = service.expiryRisk(Dataset.REAL);

        assertThat(risk.items()).extracting(ExpiryRisk.Item::component, ExpiryRisk.Item::unitsAtRisk,
                ExpiryRisk.Item::weeklyDemand, ExpiryRisk.Item::forecastStatus).containsExactly(
                org.assertj.core.groups.Tuple.tuple("PLASMA", 1L, 0.5, ForecastStatus.OK),
                org.assertj.core.groups.Tuple.tuple("RBC", 0L, null, ForecastStatus.INSUFFICIENT_DATA),
                org.assertj.core.groups.Tuple.tuple("RBC", 0L, 7.0, ForecastStatus.OK));
        assertThat(risk.totalAtRisk()).isEqualTo(1);
        assertThat(risk.updatedAt()).isEqualTo(NOW);
    }

    @Test
    void theForecastAskedForIsTheOneOfTheDataset() {
        when(reader.span(any())).thenReturn(DataSpan.nothing());
        when(reader.availableUnits(Dataset.DEMO, NOW)).thenReturn(List.of(
                new AvailableUnits("O_NEG", "RBC", List.of(NOW.plus(Duration.ofDays(1))))));
        DemandForecast forecast = (dataset, bloodType, component) ->
                dataset == Dataset.DEMO ? OptionalDouble.of(70.0) : OptionalDouble.empty();

        ExpiryRisk risk = new ExpiryRiskService(reader, forecast, Clock.fixed(NOW, ZoneOffset.UTC), () -> Duration.ZERO)
                .expiryRisk(Dataset.DEMO);

        assertThat(risk.dataset()).isEqualTo(Dataset.DEMO);
        assertThat(risk.items()).singleElement().extracting(ExpiryRisk.Item::weeklyDemand).isEqualTo(70.0);
    }
}
