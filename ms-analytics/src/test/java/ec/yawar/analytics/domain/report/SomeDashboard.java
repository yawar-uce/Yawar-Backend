package ec.yawar.analytics.domain.report;

import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.indicators.Stock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Dashboards for the tests of the reports: two weeks from Monday 20 February 2090, 26 figures. */
public final class SomeDashboard {

    public static final LocalDate FROM = LocalDate.parse("2090-02-20");
    public static final LocalDate TO = LocalDate.parse("2090-03-04");
    /** Saturday 4 March 2090, 10:00 in Guayaquil. */
    public static final Instant GENERATED = Instant.parse("2090-03-04T15:00:00Z");

    private SomeDashboard() {
    }

    public static Dashboard of(Dataset dataset) {
        return of(dataset, List.of(new Stock.Level("A_POS", "PLASMA", 2, 0), new Stock.Level("O_NEG", "RBC", 7, 1)));
    }

    /** With as many blood types as asked: two figures each. */
    public static Dashboard withLevels(Dataset dataset, int levels) {
        List<Stock.Level> items = new ArrayList<>();
        for (int i = 0; i < levels; i++) {
            items.add(new Stock.Level("TYPE_" + i, "RBC", i, 1));
        }
        return of(dataset, items);
    }

    public static Dashboard of(Dataset dataset, List<Stock.Level> levels) {
        return new Dashboard(dataset, new Period(FROM, TO), GENERATED, Instant.parse("2090-01-01T05:00:00Z"), null,
                new Stock(levels, 3),
                new Dashboard.Donations(5, List.of(new Dashboard.WeekCount(FROM, 2),
                        new Dashboard.WeekCount(FROM.plusWeeks(1), 3))),
                Dashboard.Expiry.of(0, 0),
                new Dashboard.Demand(4, 11, List.of(new Dashboard.WeekUnits(FROM, 11),
                        new Dashboard.WeekUnits(FROM.plusWeeks(1), 0)), 1, 6.0, 7.5),
                new Dashboard.Alerts(6, 8), new Dashboard.Campaigns(9, 10, 120, 13, 12, true));
    }
}
