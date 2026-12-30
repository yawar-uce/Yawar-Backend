package ec.yawar.analytics.domain.report;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.indicators.Stock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReportRowsTest {

    private static final LocalDate MONDAY = LocalDate.parse("2090-02-20");

    private static Dashboard dashboard(Dashboard.Expiry expiry, Double medianHours, Double p90Hours) {
        return new Dashboard(Dataset.REAL, new Period(LocalDate.parse("2090-02-20"), LocalDate.parse("2090-03-04")),
                Instant.parse("2090-03-04T15:00:00Z"), Instant.parse("2090-01-01T05:00:00Z"), null,
                new Stock(List.of(new Stock.Level("A_POS", "PLASMA", 2, 0), new Stock.Level("O_NEG", "RBC", 7, 1)), 3),
                new Dashboard.Donations(5, List.of(new Dashboard.WeekCount(MONDAY, 2),
                        new Dashboard.WeekCount(MONDAY.plusWeeks(1), 3))),
                expiry,
                new Dashboard.Demand(4, 11, List.of(new Dashboard.WeekUnits(MONDAY, 11),
                        new Dashboard.WeekUnits(MONDAY.plusWeeks(1), 0)), 1, medianHours, p90Hours),
                new Dashboard.Alerts(6, 8), new Dashboard.Campaigns(9, 10, 120, 13, 12, true));
    }

    private static String line(ReportRow row) {
        return row.section() + "," + row.indicator() + "," + row.bloodType() + "," + row.component() + ","
                + row.weekStart() + "," + row.value();
    }

    @Test
    void everyFigureOfTheDashboardIsARowInTheOrderOfTheDashboard() {
        List<ReportRow> rows = ReportRows.of(dashboard(Dashboard.Expiry.of(1, 4), 6.0, 7.5));

        assertThat(rows).extracting(ReportRowsTest::line).containsExactly(
                "stock,available,A_POS,PLASMA,null,2",
                "stock,reserved,A_POS,PLASMA,null,0",
                "stock,available,O_NEG,RBC,null,7",
                "stock,reserved,O_NEG,RBC,null,1",
                "stock,unknownUnits,null,null,null,3",
                "donations,total,null,null,null,5",
                "donations,byWeek,null,null,2090-02-20,2",
                "donations,byWeek,null,null,2090-02-27,3",
                "expiry,expired,null,null,null,1",
                "expiry,ended,null,null,null,4",
                "expiry,rate,null,null,null,0.25",
                "demand,requests,null,null,null,4",
                "demand,units,null,null,null,11",
                "demand,byWeek,null,null,2090-02-20,11",
                "demand,byWeek,null,null,2090-02-27,0",
                "demand,delivered,null,null,null,1",
                "demand,medianHoursToDelivery,null,null,null,6.0",
                "demand,p90HoursToDelivery,null,null,null,7.5",
                "alerts,stockCritical,null,null,null,6",
                "alerts,excursions,null,null,null,8",
                "campaigns,launched,null,null,null,9",
                "campaigns,closed,null,null,null,10",
                "campaigns,invited,null,null,null,120",
                "campaigns,appointments,null,null,null,13",
                "campaigns,donations,null,null,null,12",
                "campaigns,masked,null,null,null,true");
    }

    @Test
    void whatTheDashboardDoesNotKnowIsAnEmptyValueNotAZero() {
        List<ReportRow> rows = ReportRows.of(dashboard(Dashboard.Expiry.of(0, 0), null, null));

        assertThat(rows).filteredOn(row -> row.value().isEmpty()).extracting(ReportRow::indicator)
                .containsExactly("rate", "medianHoursToDelivery", "p90HoursToDelivery");
        assertThat(rows).filteredOn(row -> row.indicator().equals("expired")).extracting(ReportRow::value)
                .containsExactly("0");
    }

    @Test
    void everyRowHasItsNameInSpanishWithItsBloodTypeOrItsWeek() {
        List<ReportRow> rows = ReportRows.of(dashboard(Dashboard.Expiry.of(1, 4), 6.0, 7.5));

        assertThat(rows).hasSize(26);
        assertThat(rows).extracting(ReportRows::label).doesNotHaveDuplicates().contains(
                "Existencias · disponibles · O_NEG RBC", "Existencias · reservadas · A_POS PLASMA",
                "Existencias · unidades sin datos completos", "Donaciones · total",
                "Donaciones · semana del 2090-02-27", "Caducidad · tasa", "Demanda · semana del 2090-02-20",
                "Demanda · mediana de horas hasta la entrega", "Demanda · percentil 90 de horas hasta la entrega",
                "Alertas · stock crítico", "Alertas · excursiones de temperatura", "Campañas · lanzadas",
                "Campañas · donantes invitados", "Campañas · algún total oculto por ser menor que 5");
    }
}
