package ec.yawar.analytics.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.forecast.Accuracy;
import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.Interval;
import ec.yawar.analytics.domain.forecast.SeriesForecast;
import ec.yawar.analytics.domain.indicators.AvailableUnits;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.publication.Publication;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Now is Saturday 4 March 2090. The model was fitted up to the week of Monday 20 February; the week in progress is
 * that of 27 February and next week starts on Monday 6 March, at 05:00 UTC in Guayaquil.
 */
class AnnouncementsTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");
    private static final LocalDate NEXT_WEEK = LocalDate.parse("2090-03-06");
    private static final Instant NEXT_WEEK_STARTS = Instant.parse("2090-03-06T05:00:00Z");
    private static final UUID RUN = UUID.fromString("4c5d6e7f-8a9b-4c0d-9e1f-2a3b4c5d6e7f");

    /** A series whose forecast of next week (the second forecast week) is the demand given. */
    private static ModelSeries series(String bloodType, String component, double nextWeek) {
        return new ModelSeries(bloodType, component, LAST_WEEK, new SeriesForecast(ForecastStatus.OK,
                ForecastMethod.HOLT, Map.of("alpha", 0.3, "beta", 0.1), false, 20, 8,
                List.of(new Interval(99, 90, 108), new Interval(nextWeek, nextWeek * 0.7, nextWeek * 1.3),
                        new Interval(77, 70, 84), new Interval(66, 60, 72)), null, null), List.of(9.0));
    }

    private static CurrentForecast forecast(Dataset dataset, ModelSeries... series) {
        return new CurrentForecast(dataset, 3, NOW.minusSeconds(3600), NOW,
                new TrainedModel(LAST_WEEK.minusWeeks(19), LAST_WEEK, 20, 8, null, List.of(series)));
    }

    /** Units of one blood type and component: some still usable when next week starts, some expired by then. */
    private static AvailableUnits units(String bloodType, String component, int usable, int expiredByThen) {
        List<Instant> expiries = new ArrayList<>();
        for (int unit = 0; unit < usable; unit++) {
            expiries.add(NEXT_WEEK_STARTS.plusSeconds(1 + unit * 86_400L));
        }
        for (int unit = 0; unit < expiredByThen; unit++) {
            expiries.add(NEXT_WEEK_STARTS.minusSeconds(unit * 3600L));
        }
        return new AvailableUnits(bloodType, component, expiries);
    }

    private static List<Publication> shortages(CurrentForecast forecast, AvailableUnits... units) {
        return Announcements.shortages(forecast, List.of(units), NEXT_WEEK, NOW, RUN);
    }

    @Test
    void aShortageIsSaidWhenNextWeekMoreIsExpectedThanTheUnitsThatWillStillBeUsable() {
        List<Publication> said = shortages(forecast(Dataset.REAL, series("O_NEG", "RBC", 14.456)),
                units("O_NEG", "RBC", 6, 3));

        assertThat(said).hasSize(1);
        Publication shortage = said.getFirst();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("bloodType", "O_NEG");
        payload.put("component", "RBC");
        payload.put("weekStart", "2090-03-06");
        payload.put("forecastDemand", 14.46);
        payload.put("low", 10.12);
        payload.put("high", 18.79);
        payload.put("availableUnits", 6);
        payload.put("modelVersion", 3);
        payload.put("dataset", "REAL");
        payload.put("demo", false);
        assertThat(shortage.payload()).isEqualTo(payload);
        assertThat(shortage.payload().keySet()).containsExactlyElementsOf(payload.keySet());
        assertThat(shortage.eventType()).isEqualTo("analytics.shortage.predicted");
        assertThat(shortage.aggregateId()).isEqualTo("REAL:O_NEG:RBC:2090-03-06");
        assertThat(shortage.aggregateVersion()).isEqualTo(1);
        assertThat(shortage.occurredAt()).isEqualTo(NOW);
        assertThat(shortage.correlationId()).isEqualTo(RUN.toString());
        assertThat(shortage.eventId())
                .isEqualTo(Publication.idOf("analytics.shortage.predicted", "REAL:O_NEG:RBC:2090-03-06", 1));
    }

    @Test
    void thereIsNoShortageWhileTheUsableUnitsReachTheDemand() {
        CurrentForecast forecast = forecast(Dataset.REAL, series("O_NEG", "RBC", 5), series("A_POS", "PLASMA", 5.01),
                series("B_POS", "RBC", 4.99), series("AB_NEG", "PLATELETS", 0));

        List<Publication> said = shortages(forecast, units("O_NEG", "RBC", 5, 0), units("A_POS", "PLASMA", 5, 9),
                units("B_POS", "RBC", 5, 0));

        assertThat(said).extracting(Publication::aggregateId).as("only where 5.01 units are expected and 5 remain")
                .containsExactly("REAL:A_POS:PLASMA:2090-03-06");
        assertThat(said.getFirst().payload()).containsEntry("availableUnits", 5).containsEntry("forecastDemand", 5.01);
    }

    @Test
    void aUnitThatExpiresBeforeNextWeekStartsDoesNotCountAndUnitsOfOtherSeriesNeither() {
        CurrentForecast forecast = forecast(Dataset.REAL, series("O_NEG", "RBC", 3));

        List<Publication> said = shortages(forecast, units("O_NEG", "RBC", 2, 7), units("O_NEG", "PLASMA", 9, 0),
                units("O_POS", "RBC", 9, 0));

        assertThat(said).hasSize(1);
        assertThat(said.getFirst().payload()).containsEntry("availableUnits", 2);
        assertThat(shortages(forecast, units("O_NEG", "RBC", 3, 7))).as("with one more usable unit").isEmpty();
    }

    @Test
    void withoutAnyUnitEveryExpectedDemandIsAShortageAndNoDemandIsNone() {
        CurrentForecast forecast = forecast(Dataset.REAL, series("O_NEG", "RBC", 0.004), series("O_POS", "RBC", 0.006),
                series("A_NEG", "RBC", 2));

        List<Publication> said = shortages(forecast);

        assertThat(said).extracting(Publication::aggregateId)
                .containsExactly("REAL:O_POS:RBC:2090-03-06", "REAL:A_NEG:RBC:2090-03-06");
        assertThat(said).allSatisfy(shortage -> assertThat(shortage.payload()).containsEntry("availableUnits", 0));
        assertThat(said.getFirst().payload()).as("what is compared is what is said").containsEntry("forecastDemand", 0.01);
    }

    @Test
    void theShortagesOfFictitiousDemandSayThatTheyAre() {
        List<Publication> said = shortages(forecast(Dataset.DEMO, series("O_NEG", "RBC", 14.5)));

        assertThat(said).hasSize(1);
        assertThat(said.getFirst().payload()).containsEntry("dataset", "DEMO").containsEntry("demo", true);
        assertThat(said.getFirst().aggregateId()).isEqualTo("DEMO:O_NEG:RBC:2090-03-06");
        assertThat(said.getFirst().eventId()).as("it is not the shortage of the real dataset")
                .isNotEqualTo(Publication.idOf("analytics.shortage.predicted", "REAL:O_NEG:RBC:2090-03-06", 1));
    }

    @Test
    void theSameShortageSaidAgainInTheSameWeekIsTheSameMessage() {
        CurrentForecast forecast = forecast(Dataset.REAL, series("O_NEG", "RBC", 14.5));

        List<Publication> first = shortages(forecast, units("O_NEG", "RBC", 6, 0));
        List<Publication> later = Announcements.shortages(forecast, List.of(units("O_NEG", "RBC", 2, 0)), NEXT_WEEK,
                NOW.plusSeconds(86_400), UUID.randomUUID());
        List<Publication> nextWeek = Announcements.shortages(forecast, List.of(), NEXT_WEEK.plusWeeks(1),
                NOW.plusSeconds(7 * 86_400L), RUN);

        assertThat(first).hasSize(1);
        assertThat(later).hasSize(1);
        assertThat(later.getFirst().eventId()).isEqualTo(first.getFirst().eventId());
        assertThat(nextWeek).hasSize(1);
        assertThat(nextWeek.getFirst().eventId()).as("another week is another shortage")
                .isNotEqualTo(first.getFirst().eventId());
        assertThat(nextWeek.getFirst().payload()).containsEntry("weekStart", "2090-03-13")
                .containsEntry("forecastDemand", 77.0);
    }

    @Test
    void aSeriesWithoutForecastOrAForecastThatDoesNotReachNextWeekSaysNothing() {
        ModelSeries unknown = new ModelSeries("AB_NEG", "PLATELETS", LAST_WEEK, SeriesForecast.insufficient(2),
                List.of(0.0, 1.0));
        CurrentForecast forecast = forecast(Dataset.REAL, unknown, series("O_NEG", "RBC", 14.5));

        assertThat(shortages(forecast)).extracting(Publication::aggregateId)
                .containsExactly("REAL:O_NEG:RBC:2090-03-06");
        assertThat(Announcements.shortages(forecast, List.of(), LAST_WEEK.plusWeeks(4), NOW, RUN))
                .as("the last week it forecasts").extracting(shortage -> shortage.payload().get("forecastDemand"))
                .containsExactly(66.0);
        assertThat(Announcements.shortages(forecast, List.of(), LAST_WEEK.plusWeeks(5), NOW, RUN))
                .as("a week it does not forecast").isEmpty();
        assertThat(Announcements.shortages(forecast, List.of(), LAST_WEEK, NOW, RUN)).as("a week of its history")
                .isEmpty();
    }

    @Test
    void aNewCurrentVersionIsSaidWithItsErrorsOncePerDatasetAndVersion() {
        ModelSeries unknown = new ModelSeries("AB_NEG", "PLATELETS", LAST_WEEK, SeriesForecast.insufficient(2),
                List.of(0.0, 1.0));
        ModelVersion version = new ModelVersion(Dataset.DEMO, 3, ModelStatus.CURRENT, NOW.minusSeconds(48), RUN,
                new TrainedModel(LAST_WEEK.minusWeeks(19), LAST_WEEK, 20, 8,
                        new Accuracy(256, 0.40414, 74, 0.15949, 0.78125, 9, 60),
                        List.of(series("O_NEG", "RBC", 14.5), series("O_POS", "RBC", 3), unknown)));

        Publication said = Announcements.forecastUpdated(version, RUN);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("modelVersion", 3);
        payload.put("dataset", "DEMO");
        payload.put("weekStart", "2090-02-27");
        payload.put("trainedAt", "2090-03-04T14:59:12Z");
        payload.put("series", 2);
        payload.put("backtestWeeks", 8);
        payload.put("wape", 0.1595);
        payload.put("mape", 0.4041);
        payload.put("mapeSkippedWeeks", 74);
        payload.put("intervalCoverage", 0.7813);
        assertThat(said.payload()).isEqualTo(payload);
        assertThat(said.payload().keySet()).containsExactlyElementsOf(payload.keySet());
        assertThat(said.eventType()).isEqualTo("analytics.forecast.updated");
        assertThat(said.aggregateId()).isEqualTo("DEMO");
        assertThat(said.aggregateVersion()).isEqualTo(3);
        assertThat(said.occurredAt()).isEqualTo(NOW.minusSeconds(48));
        assertThat(said.correlationId()).isEqualTo(RUN.toString());
        assertThat(said.eventId()).isEqualTo(Publication.idOf("analytics.forecast.updated", "DEMO", 3));
        assertThat(Announcements.forecastUpdated(version.replaced(), UUID.randomUUID()).eventId())
                .as("said again by another run").isEqualTo(said.eventId());
    }

    @Test
    void aVersionWithoutBacktestSaysNoErrors() {
        ModelVersion version = new ModelVersion(Dataset.REAL, 1, ModelStatus.CURRENT, NOW, RUN,
                new TrainedModel(LAST_WEEK.minusWeeks(3), LAST_WEEK, 4, 0, null, List.of(series("O_NEG", "RBC", 2))));

        Publication said = Announcements.forecastUpdated(version, RUN);

        assertThat(said.payload()).hasSize(10);
        assertThat(said.payload()).containsEntry("wape", null).containsEntry("mape", null)
                .containsEntry("intervalCoverage", null).containsEntry("mapeSkippedWeeks", 0)
                .containsEntry("backtestWeeks", 0).containsEntry("series", 1).containsEntry("dataset", "REAL");
    }
}
