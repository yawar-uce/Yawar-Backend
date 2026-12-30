package ec.yawar.analytics.application.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.application.publication.InMemoryPublications;
import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.Interval;
import ec.yawar.analytics.domain.forecast.SeriesForecast;
import ec.yawar.analytics.domain.indicators.AvailableUnits;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelSeries;
import ec.yawar.analytics.domain.model.ModelStatus;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainedModel;
import ec.yawar.analytics.domain.model.TrainingRun;
import ec.yawar.analytics.domain.model.TrainingRun.Trigger;
import ec.yawar.analytics.domain.publication.Publication;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Now is Saturday 4 March 2090: next week starts on Monday 6 March, at 05:00 UTC in Guayaquil. */
class AnnouncerTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    private static final Instant NEXT_WEEK_STARTS = Instant.parse("2090-03-06T05:00:00Z");
    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");
    private static final UUID RUN = UUID.fromString("4c5d6e7f-8a9b-4c0d-9e1f-2a3b4c5d6e7f");

    private final InMemoryPublications publications = new InMemoryPublications();
    private final IndicatorsReader reader = mock(IndicatorsReader.class);
    private boolean publishDemoShortages;
    private final Announcer announcer = new Announcer(reader, publications, () -> publishDemoShortages,
            Clock.fixed(NOW, ZoneOffset.UTC));

    /** Two series: 14.5 units of O negative red cells and 3 of A positive plasma are expected next week. */
    private static TrainedModel model() {
        return new TrainedModel(LAST_WEEK.minusWeeks(19), LAST_WEEK, 20, 8, null,
                List.of(series("O_NEG", "RBC", 14.5), series("A_POS", "PLASMA", 3)));
    }

    private static ModelSeries series(String bloodType, String component, double nextWeek) {
        return new ModelSeries(bloodType, component, LAST_WEEK, new SeriesForecast(ForecastStatus.OK,
                ForecastMethod.HOLT, Map.of("alpha", 0.3, "beta", 0.1), false, 20, 8,
                List.of(new Interval(99, 90, 108), new Interval(nextWeek, nextWeek - 1, nextWeek + 1)), null, null),
                List.of(9.0));
    }

    private static TrainingRun run(Dataset dataset) {
        return TrainingRun.queued(RUN, dataset, Trigger.MANUAL, NOW).started(NOW);
    }

    private static ModelVersion version(Dataset dataset, int number) {
        return new ModelVersion(dataset, number, ModelStatus.CURRENT, NOW.minusSeconds(60), RUN, model());
    }

    private static CurrentForecast forecast(Dataset dataset, int version) {
        return new CurrentForecast(dataset, version, NOW.minusSeconds(60), NOW, model());
    }

    private List<String> kept() {
        return publications.kept.values().stream()
                .map(publication -> publication.eventType() + " " + publication.aggregateId()).toList();
    }

    @Test
    void itKeepsTheCurrentVersionAndTheShortagesOfNextWeek() {
        when(reader.availableUnits(Dataset.REAL, NEXT_WEEK_STARTS)).thenReturn(List.of(
                new AvailableUnits("O_NEG", "RBC", List.of(NEXT_WEEK_STARTS.plusSeconds(60))),
                new AvailableUnits("A_POS", "PLASMA", List.of(NEXT_WEEK_STARTS.plusSeconds(60),
                        NEXT_WEEK_STARTS.plusSeconds(61), NEXT_WEEK_STARTS.plusSeconds(62)))));

        int kept = announcer.announce(run(Dataset.REAL), version(Dataset.REAL, 2), forecast(Dataset.REAL, 2));

        assertThat(kept).isEqualTo(2);
        assertThat(kept()).containsExactly("analytics.forecast.updated REAL",
                "analytics.shortage.predicted REAL:O_NEG:RBC:2090-03-06");
        assertThat(publications.kept.values()).extracting(Publication::correlationId).containsOnly(RUN.toString());
        Publication shortage = publications.kept.values().stream().skip(1).findFirst().orElseThrow();
        assertThat(shortage.payload()).containsEntry("availableUnits", 1).containsEntry("forecastDemand", 14.5)
                .containsEntry("modelVersion", 2).containsEntry("demo", false);
        assertThat(shortage.occurredAt()).isEqualTo(NOW);
        assertThat(publications.publishedAt).as("it only keeps them: the relay publishes").isEmpty();
    }

    @Test
    void sayingItAgainKeepsNothingNew() {
        when(reader.availableUnits(any(), any())).thenReturn(List.of());
        assertThat(announcer.announce(run(Dataset.REAL), version(Dataset.REAL, 2), forecast(Dataset.REAL, 2)))
                .as("the version and two shortages").isEqualTo(3);
        Map<UUID, Publication> first = Map.copyOf(publications.kept);

        int again = announcer.announce(TrainingRun.queued(UUID.randomUUID(), Dataset.REAL, Trigger.SCHEDULED, NOW),
                version(Dataset.REAL, 2), forecast(Dataset.REAL, 2));

        assertThat(again).isZero();
        assertThat(publications.kept).isEqualTo(first);
    }

    @Test
    void theShortagesOfFictitiousDemandAreKeptOnlyWhenSomebodyAskedForThem() {
        when(reader.availableUnits(any(), any())).thenReturn(List.of());

        int kept = announcer.announce(run(Dataset.DEMO), version(Dataset.DEMO, 1), forecast(Dataset.DEMO, 1));

        assertThat(kept).isEqualTo(1);
        assertThat(kept()).containsExactly("analytics.forecast.updated DEMO");
        verify(reader, never()).availableUnits(any(), any());

        publishDemoShortages = true;
        int now = announcer.announce(run(Dataset.DEMO), version(Dataset.DEMO, 1), forecast(Dataset.DEMO, 1));

        assertThat(now).isEqualTo(2);
        assertThat(kept()).containsExactly("analytics.forecast.updated DEMO",
                "analytics.shortage.predicted DEMO:O_NEG:RBC:2090-03-06",
                "analytics.shortage.predicted DEMO:A_POS:PLASMA:2090-03-06");
        assertThat(publications.kept.values()).filteredOn(one -> one.eventType().endsWith("predicted"))
                .allSatisfy(one -> assertThat(one.payload()).containsEntry("demo", true)
                        .containsEntry("dataset", "DEMO"));
    }

    @Test
    void theRealShortagesAreAlwaysKept() {
        when(reader.availableUnits(any(), any())).thenReturn(List.of());
        publishDemoShortages = false;

        int kept = announcer.announce(run(Dataset.REAL), version(Dataset.REAL, 1), forecast(Dataset.REAL, 1));

        assertThat(kept).isEqualTo(3);
        verify(reader).availableUnits(Dataset.REAL, NEXT_WEEK_STARTS);
        assertThat(publications.kept.values()).filteredOn(one -> one.eventType().endsWith("predicted")).hasSize(2)
                .allSatisfy(one -> assertThat(one.payload()).containsEntry("demo", false));
    }

    @Test
    void whenTheDatabaseDoesNotAnswerItSaysSo() {
        when(reader.availableUnits(any(), any())).thenThrow(new AnalyticsUnavailableException("down", null));

        assertThatThrownBy(() -> announcer.announce(run(Dataset.REAL), version(Dataset.REAL, 1),
                forecast(Dataset.REAL, 1))).isInstanceOf(AnalyticsUnavailableException.class);

        doReturn(List.of()).when(reader).availableUnits(any(), any());
        publications.failure = new AnalyticsUnavailableException("down", null);
        assertThatThrownBy(() -> announcer.announce(run(Dataset.DEMO), version(Dataset.DEMO, 1),
                forecast(Dataset.DEMO, 1))).isInstanceOf(AnalyticsUnavailableException.class);
    }
}
