package ec.yawar.analytics.application.indicators;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.analytics.domain.indicators.AvailableUnits;
import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.InvalidPeriodException;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.indicators.Stock;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DashboardServiceTest {

    /** 22:00 of 4 March in Guayaquil, already the 5th in UTC. */
    private static final Instant NOW = Instant.parse("2090-03-05T03:00:00Z");
    private static final UUID POINT = UUID.fromString("0e3f1d5c-0000-4000-8000-000000000001");
    private static final DataSpan SPAN = new DataSpan(Instant.parse("2090-01-01T00:00:00Z"), NOW.minusSeconds(5));

    private final Reader reader = new Reader();
    private final DashboardService service = new DashboardService(reader, Clock.fixed(NOW, ZoneOffset.UTC),
            () -> java.time.Duration.ZERO);

    @Test
    void withoutDatesItAnswersTheThirtyDaysThatEndTodayInTheNetwork() {
        Dashboard dashboard = service.dashboard(Dataset.REAL, null, null, null);

        assertThat(dashboard.period()).isEqualTo(new Period(LocalDate.parse("2090-02-03"), LocalDate.parse("2090-03-04")));
        assertThat(reader.calls).contains("donations REAL " + dashboard.period() + " null")
                .noneMatch(call -> call.contains("to=2090-03-05"));
    }

    @Test
    void itPutsTogetherWhatTheReaderSaysOfThatDatasetPeriodAndPoint() {
        Dashboard dashboard = service.dashboard(Dataset.DEMO, LocalDate.parse("2090-02-27"),
                LocalDate.parse("2090-03-01"), POINT);

        Period period = new Period(LocalDate.parse("2090-02-27"), LocalDate.parse("2090-03-01"));
        assertThat(dashboard.dataset()).isEqualTo(Dataset.DEMO);
        assertThat(dashboard.period()).isEqualTo(period);
        assertThat(dashboard.pointId()).isEqualTo(POINT);
        assertThat(dashboard.dataSince()).isEqualTo(SPAN.dataSince());
        assertThat(dashboard.updatedAt()).isEqualTo(SPAN.updatedAt());
        assertThat(dashboard.stock()).isEqualTo(new Stock(List.of(new Stock.Level("O_NEG", "RBC", 4, 1)), 2));
        assertThat(dashboard.donations()).isEqualTo(Dashboard.Donations.of(period, Map.of(period.from(), 9L)));
        assertThat(dashboard.expiry()).isEqualTo(Dashboard.Expiry.of(3, 40));
        assertThat(dashboard.demand().units()).isEqualTo(13);
        assertThat(dashboard.alerts()).isEqualTo(new Dashboard.Alerts(4, 1));
        assertThat(dashboard.campaigns()).isEqualTo(new Dashboard.Campaigns(2, 1, 100, 12, 0, true));
        assertThat(reader.calls).containsExactlyInAnyOrder(
                "span DEMO",
                "stock DEMO " + POINT + " " + NOW,
                "donations DEMO " + period + " " + POINT,
                "expiry DEMO " + period + " " + POINT,
                "demand DEMO " + period,
                "alerts DEMO " + period + " " + POINT,
                "campaigns DEMO " + period);
    }

    @Test
    void theSameQuestionIsNotReadAgainWhileItsAnswerIsRemembered() {
        DashboardService remembering = new DashboardService(reader, Clock.fixed(NOW, ZoneOffset.UTC),
                () -> java.time.Duration.ofMinutes(1));

        Dashboard first = remembering.dashboard(Dataset.REAL, null, null, POINT);
        int reads = reader.calls.size();
        Dashboard again = remembering.dashboard(Dataset.REAL, LocalDate.parse("2090-02-03"),
                LocalDate.parse("2090-03-04"), POINT);

        assertThat(again).as("the default period written out is the same question").isSameAs(first);
        assertThat(reader.calls).hasSize(reads);
        // Another point, another dataset or another period is another question.
        remembering.dashboard(Dataset.REAL, null, null, null);
        remembering.dashboard(Dataset.DEMO, null, null, POINT);
        remembering.dashboard(Dataset.REAL, LocalDate.parse("2090-02-04"), null, POINT);
        assertThat(reader.calls).hasSize(4 * reads);
    }

    @Test
    void datesThatMakeNoPeriodAreRefusedBeforeAnythingIsRead() {
        assertThatThrownBy(() -> service.dashboard(Dataset.REAL, LocalDate.parse("2090-03-02"),
                LocalDate.parse("2090-03-01"), null)).isInstanceOf(InvalidPeriodException.class);

        assertThat(reader.calls).isEmpty();
    }

    @Test
    void whenTheHistoryCannotBeReadThereIsNoDashboard() {
        reader.down = true;

        assertThatThrownBy(() -> service.dashboard(Dataset.REAL, null, null, null))
                .isInstanceOf(AnalyticsUnavailableException.class);
    }

    /** Answers fixed figures and writes down what it was asked. */
    private static final class Reader implements IndicatorsReader {

        private final List<String> calls = new ArrayList<>();
        private boolean down;

        private void asked(String call) {
            if (down) {
                throw new AnalyticsUnavailableException("down", null);
            }
            calls.add(call);
        }

        @Override
        public Stock stock(Dataset dataset, UUID pointId, Instant now) {
            asked("stock " + dataset + " " + pointId + " " + now);
            return new Stock(List.of(new Stock.Level("O_NEG", "RBC", 4, 1)), 2);
        }

        @Override
        public List<AvailableUnits> availableUnits(Dataset dataset, Instant now) {
            throw new AssertionError("the dashboard does not look at single units");
        }

        @Override
        public DataSpan span(Dataset dataset) {
            asked("span " + dataset);
            return SPAN;
        }

        @Override
        public Dashboard.Donations donations(Dataset dataset, Period period, UUID pointId) {
            asked("donations " + dataset + " " + period + " " + pointId);
            return Dashboard.Donations.of(period, Map.of(period.from(), 9L));
        }

        @Override
        public Dashboard.Expiry expiry(Dataset dataset, Period period, UUID pointId) {
            asked("expiry " + dataset + " " + period + " " + pointId);
            return Dashboard.Expiry.of(3, 40);
        }

        @Override
        public Dashboard.Demand demand(Dataset dataset, Period period) {
            asked("demand " + dataset + " " + period);
            return Dashboard.Demand.of(period, 5, Map.of(period.from(), 13L), 2, 5.5, 20.0);
        }

        @Override
        public Dashboard.Alerts alerts(Dataset dataset, Period period, UUID pointId) {
            asked("alerts " + dataset + " " + period + " " + pointId);
            return new Dashboard.Alerts(4, 1);
        }

        @Override
        public Dashboard.Campaigns campaigns(Dataset dataset, Period period) {
            asked("campaigns " + dataset + " " + period);
            return new Dashboard.Campaigns(2, 1, 100, 12, 0, true);
        }
    }
}
