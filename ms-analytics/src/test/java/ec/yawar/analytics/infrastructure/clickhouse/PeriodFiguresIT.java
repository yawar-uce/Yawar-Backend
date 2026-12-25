package ec.yawar.analytics.infrastructure.clickhouse;

import static ec.yawar.analytics.History.available;
import static ec.yawar.analytics.History.campaignClosed;
import static ec.yawar.analytics.History.campaignLaunched;
import static ec.yawar.analytics.History.delivered;
import static ec.yawar.analytics.History.discarded;
import static ec.yawar.analytics.History.donation;
import static ec.yawar.analytics.History.excursion;
import static ec.yawar.analytics.History.expired;
import static ec.yawar.analytics.History.requestCreated;
import static ec.yawar.analytics.History.requestDelivered;
import static ec.yawar.analytics.History.reserved;
import static ec.yawar.analytics.History.stockCritical;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.History.Event;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.domain.indicators.Dashboard.Alerts;
import ec.yawar.analytics.domain.indicators.Dashboard.Campaigns;
import ec.yawar.analytics.domain.indicators.Dashboard.Demand;
import ec.yawar.analytics.domain.indicators.Dashboard.Donations;
import ec.yawar.analytics.domain.indicators.Dashboard.Expiry;
import ec.yawar.analytics.domain.indicators.Dashboard.WeekCount;
import ec.yawar.analytics.domain.indicators.Dashboard.WeekUnits;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The figures of a period, counted from the history in real ClickHouse. The period is 1 to 12 March 2090 in
 * Guayaquil (UTC-5): it starts at 05:00 UTC of the 1st and ends just before 05:00 UTC of the 13th. Mondays: 27
 * February, 6 and 13 March.
 */
class PeriodFiguresIT extends AbstractAnalyticsIT {

    private static final Period PERIOD = new Period(LocalDate.parse("2090-03-01"), LocalDate.parse("2090-03-12"));
    private static final Instant FIRST_INSTANT = Instant.parse("2090-03-01T05:00:00Z");
    private static final Instant AFTER = Instant.parse("2090-03-13T05:00:00Z");
    private static final LocalDate WEEK_1 = LocalDate.parse("2090-02-27");
    private static final LocalDate WEEK_2 = LocalDate.parse("2090-03-06");
    private static final Instant EXPIRES = Instant.parse("2090-06-01T00:00:00Z");
    private static final String POINT = "0e3f1d5c-0000-4000-8000-000000000001";
    private static final String OTHER_POINT = "0e3f1d5c-0000-4000-8000-000000000002";

    @Autowired IndicatorsReader indicators;

    @BeforeEach
    void emptyHistory() {
        History.clear(clickHouse);
    }

    @Test
    void donationsAreCountedInTheWeekOfTheNetworkInWhichTheyWereRecorded() {
        History.write(clickHouse, NOW,
                donation("before", FIRST_INSTANT.minusMillis(1), POINT),
                donation("first", FIRST_INSTANT, POINT),
                // Sunday 5 March 23:59 in Guayaquil is already Monday in UTC: it belongs to the first week.
                donation("sunday-night", Instant.parse("2090-03-06T04:59:59.999Z"), POINT),
                donation("monday", Instant.parse("2090-03-06T05:00:00Z"), POINT),
                donation("elsewhere", Instant.parse("2090-03-08T15:00:00Z"), OTHER_POINT),
                donation("last", AFTER.minusMillis(1), POINT),
                donation("after", AFTER, POINT));

        Donations network = indicators.donations(Dataset.REAL, PERIOD, null);
        Donations point = indicators.donations(Dataset.REAL, PERIOD, UUID.fromString(POINT));

        assertThat(network.byWeek()).containsExactly(new WeekCount(WEEK_1, 2), new WeekCount(WEEK_2, 3));
        assertThat(network.total()).isEqualTo(5);
        assertThat(point.byWeek()).containsExactly(new WeekCount(WEEK_1, 2), new WeekCount(WEEK_2, 2));
        assertThat(indicators.donations(Dataset.DEMO, PERIOD, null).total()).as("no donation is fictitious").isZero();
    }

    @Test
    void theExpiryRateCountsTheUnitsWhoseLifeEndedInThePeriod() {
        Instant inside = Instant.parse("2090-03-05T12:00:00Z");
        List<Event> events = new ArrayList<>();
        for (String unit : List.of("e1", "e2", "e3")) {
            events.add(available(unit, 2, FIRST_INSTANT, POINT, "O_NEG", "PLATELETS", inside));
            events.add(expired(unit, 3, inside, POINT, "O_NEG", "PLATELETS", inside));
        }
        events.add(available("elsewhere", 2, FIRST_INSTANT, OTHER_POINT, "O_NEG", "PLATELETS", inside));
        events.add(expired("elsewhere", 3, inside, OTHER_POINT, "O_NEG", "PLATELETS", inside));
        events.add(available("d1", 2, FIRST_INSTANT, POINT, "A_POS", "RBC", EXPIRES));
        events.add(discarded("d1", 3, inside, POINT, "A_POS", "RBC", null));
        for (String unit : List.of("g1", "g2", "g3")) {
            events.add(available(unit, 2, FIRST_INSTANT, POINT, "A_POS", "RBC", EXPIRES));
        }
        events.add(reserved("r1", 1, inside, "A_POS", "RBC", POINT, EXPIRES, "g1", "g2", "g3"));
        events.add(delivered("r1", 3, inside.plusSeconds(3600), "g1", "g2", "g3"));
        // Ended outside the period, and one that has not ended.
        events.add(available("early", 2, FIRST_INSTANT.minusSeconds(7200), POINT, "O_NEG", "RBC", EXPIRES));
        events.add(expired("early", 3, FIRST_INSTANT.minusMillis(1), POINT, "O_NEG", "RBC", EXPIRES));
        events.add(available("late", 2, FIRST_INSTANT, POINT, "O_NEG", "RBC", EXPIRES));
        events.add(expired("late", 3, AFTER, POINT, "O_NEG", "RBC", EXPIRES));
        events.add(available("alive", 2, FIRST_INSTANT, POINT, "O_NEG", "RBC", EXPIRES));
        History.write(clickHouse, NOW, events);

        Expiry network = indicators.expiry(Dataset.REAL, PERIOD, null);
        Expiry point = indicators.expiry(Dataset.REAL, PERIOD, UUID.fromString(POINT));

        assertThat(network).isEqualTo(new Expiry(4, 8, 0.5));
        assertThat(point.expired()).isEqualTo(3);
        assertThat(point.ended()).isEqualTo(7);
        assertThat(point.rate()).isCloseTo(3.0 / 7, within(1e-12));
        assertThat(indicators.expiry(Dataset.DEMO, PERIOD, null)).isEqualTo(new Expiry(0, 0, null));
    }

    @Test
    void withoutEndedUnitsTheRateIsUnknown() {
        History.write(clickHouse, NOW, available("alive", 2, FIRST_INSTANT, POINT, "O_NEG", "RBC", EXPIRES));

        assertThat(indicators.expiry(Dataset.REAL, PERIOD, null)).isEqualTo(new Expiry(0, 0, null));
    }

    @Test
    void theDemandIsWhatTheHospitalsAskedForPerWeek() {
        History.write(clickHouse, NOW,
                requestCreated("before", FIRST_INSTANT.minusMillis(1), "O_NEG", "RBC", 50),
                requestCreated("q1", FIRST_INSTANT, "O_NEG", "RBC", 3),
                requestCreated("q2", Instant.parse("2090-03-06T04:59:59.999Z"), "A_POS", "PLASMA", 2),
                requestCreated("q3", Instant.parse("2090-03-06T05:00:00Z"), "O_NEG", "RBC", 7),
                requestCreated("q4", AFTER.minusMillis(1), "O_NEG", "RBC", 1),
                requestCreated("after", AFTER, "O_NEG", "RBC", 60));

        Demand demand = indicators.demand(Dataset.REAL, PERIOD);

        assertThat(demand.requests()).isEqualTo(4);
        assertThat(demand.units()).isEqualTo(13);
        assertThat(demand.byWeek()).containsExactly(new WeekUnits(WEEK_1, 5), new WeekUnits(WEEK_2, 8));
        assertThat(demand.delivered()).isZero();
        assertThat(demand.medianHoursToDelivery()).isNull();
        assertThat(demand.p90HoursToDelivery()).isNull();
    }

    @Test
    void theTimeToDeliveryIsTheMedianAndTheNinetiethPercentileOfTheHours() {
        Instant created = Instant.parse("2090-03-02T12:00:00Z");
        List<Event> events = new ArrayList<>();
        // Ten requests delivered 1, 2 … 10 hours after they were created.
        for (int hours = 1; hours <= 10; hours++) {
            events.add(requestCreated("q" + hours, created, "O_NEG", "RBC", 1));
            events.add(requestDelivered("q" + hours, created.plusSeconds(3600L * hours), "O_NEG", "RBC", 1));
        }
        // Created before the period and delivered in it: it counts, 30 minutes.
        events.add(requestCreated("old", FIRST_INSTANT.minusSeconds(900), "O_NEG", "RBC", 1));
        events.add(requestDelivered("old", FIRST_INSTANT.plusSeconds(900), "O_NEG", "RBC", 1));
        // Its creation is not known: no time can be given. And one delivered after the period.
        events.add(requestDelivered("unknown", created, "O_NEG", "RBC", 1));
        events.add(requestCreated("late", created, "O_NEG", "RBC", 1));
        events.add(requestDelivered("late", AFTER, "O_NEG", "RBC", 1));
        History.write(clickHouse, NOW, events);

        Demand demand = indicators.demand(Dataset.REAL, PERIOD);

        // Sorted hours: 0.5, 1, 2 … 10 (eleven values). Median: the sixth, 5. Percentile 90: position 0.9 x 10 = 9, 9.
        assertThat(demand.delivered()).isEqualTo(11);
        assertThat(demand.medianHoursToDelivery()).isCloseTo(5.0, within(1e-9));
        assertThat(demand.p90HoursToDelivery()).isCloseTo(9.0, within(1e-9));
        assertThat(demand.requests()).as("created in the period").isEqualTo(11);
    }

    @Test
    void alertsCountLowStockAndTheExcursionsOfTheirDataset() {
        Instant inside = Instant.parse("2090-03-05T12:00:00Z");
        History.write(clickHouse, NOW,
                stockCritical(POINT, inside, "O_NEG", "RBC"),
                stockCritical(POINT, inside.plusSeconds(60), "A_POS", "RBC"),
                stockCritical(OTHER_POINT, inside, "O_NEG", "RBC"),
                stockCritical(POINT, AFTER, "O_NEG", "RBC"),
                excursion("real-1", inside, null),
                excursion("real-2", inside, false),
                excursion("demo-1", inside, true),
                excursion("real-before", FIRST_INSTANT.minusMillis(1), null));

        assertThat(indicators.alerts(Dataset.REAL, PERIOD, null)).isEqualTo(new Alerts(3, 2));
        assertThat(indicators.alerts(Dataset.REAL, PERIOD, UUID.fromString(POINT)))
                .as("the excursions are always those of the network").isEqualTo(new Alerts(2, 2));
        assertThat(indicators.alerts(Dataset.DEMO, PERIOD, null)).isEqualTo(new Alerts(0, 1));
    }

    @Test
    void campaignsAddTheTotalsOfTheClosedOnesAndSayWhenOneWasMasked() {
        Instant inside = Instant.parse("2090-03-05T12:00:00Z");
        History.write(clickHouse, NOW,
                campaignLaunched("c1", inside, false),
                campaignClosed("c1", inside.plusSeconds(3600), false, 100, 12, 6),
                campaignLaunched("c2", inside, false),
                campaignClosed("c2", inside.plusSeconds(7200), false, 40, 5, 5),
                campaignLaunched("open", inside, false),
                campaignLaunched("demo", inside, true),
                campaignClosed("demo", inside.plusSeconds(60), true, 1000, null, 0),
                campaignClosed("closed-later", AFTER, false, 9, 9, 9));

        assertThat(indicators.campaigns(Dataset.REAL, PERIOD)).isEqualTo(new Campaigns(3, 2, 140, 17, 11, false));
        assertThat(indicators.campaigns(Dataset.DEMO, PERIOD)).isEqualTo(new Campaigns(1, 1, 1000, 0, 0, true));
    }

    @Test
    void aMaskedTotalAddsZeroAndMarksTheSums() {
        Instant inside = Instant.parse("2090-03-05T12:00:00Z");
        History.write(clickHouse, NOW,
                campaignClosed("c1", inside, false, 100, 12, null),
                campaignClosed("c2", inside, false, 40, 5, 5));

        assertThat(indicators.campaigns(Dataset.REAL, PERIOD)).isEqualTo(new Campaigns(0, 2, 140, 17, 5, true));
    }

    @Test
    void theSpanSaysSinceWhenThereAreDataOfEachDataset() {
        assertThat(indicators.span(Dataset.REAL)).isEqualTo(DataSpan.nothing());

        Instant first = Instant.parse("2090-02-10T08:00:00.123Z");
        History.write(clickHouse, NOW,
                donation("d1", first.plusSeconds(60), POINT),
                donation("d0", first, POINT),
                excursion("demo-1", first.minusSeconds(86400), true));

        assertThat(indicators.span(Dataset.REAL)).isEqualTo(new DataSpan(first, NOW.plusMillis(1)));
        assertThat(indicators.span(Dataset.DEMO)).isEqualTo(new DataSpan(first.minusSeconds(86400), NOW.plusMillis(2)));
    }

    @Test
    void withoutClickHouseNoFigureIsAnswered() {
        LINE.cut();

        assertThatThrownBy(() -> indicators.span(Dataset.REAL)).isInstanceOf(AnalyticsUnavailableException.class);
        assertThatThrownBy(() -> indicators.donations(Dataset.REAL, PERIOD, null))
                .isInstanceOf(AnalyticsUnavailableException.class);
        assertThatThrownBy(() -> indicators.expiry(Dataset.REAL, PERIOD, null))
                .isInstanceOf(AnalyticsUnavailableException.class);
        assertThatThrownBy(() -> indicators.demand(Dataset.REAL, PERIOD))
                .isInstanceOf(AnalyticsUnavailableException.class);
        assertThatThrownBy(() -> indicators.alerts(Dataset.REAL, PERIOD, null))
                .isInstanceOf(AnalyticsUnavailableException.class);
        assertThatThrownBy(() -> indicators.campaigns(Dataset.REAL, PERIOD))
                .isInstanceOf(AnalyticsUnavailableException.class);
    }
}
