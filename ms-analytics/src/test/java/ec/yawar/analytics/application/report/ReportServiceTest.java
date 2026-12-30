package ec.yawar.analytics.application.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.indicators.DashboardService;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.report.ReportDocument;
import ec.yawar.analytics.domain.report.ReportFormat;
import ec.yawar.analytics.domain.report.ReportRows;
import ec.yawar.analytics.domain.report.SomeDashboard;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReportServiceTest {

    private static final Instant NOW = Instant.parse("2090-03-05T02:30:00Z");

    private final DashboardService dashboards = mock(DashboardService.class);
    private final List<ReportDocument> written = new ArrayList<>();
    private final PdfWriter pdf = document -> {
        written.add(document);
        return new byte[] {'%', 'P', 'D', 'F'};
    };
    private final ReportService reports = new ReportService(dashboards, pdf, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void theCsvHasTheFiguresOfTheDashboardOfThatPeriodAndDataset() {
        when(dashboards.dashboard(Dataset.REAL, SomeDashboard.FROM, SomeDashboard.TO, null))
                .thenReturn(SomeDashboard.of(Dataset.REAL));

        Report report = reports.report(ReportFormat.CSV, Dataset.REAL, SomeDashboard.FROM, SomeDashboard.TO);

        assertThat(report.fileName()).isEqualTo("yawar-indicadores-2090-02-20-2090-03-04.csv");
        assertThat(report.contentType()).isEqualTo("text/csv;charset=UTF-8");
        assertThat(new String(report.content(), StandardCharsets.UTF_8).split("\r\n")).hasSize(27).startsWith(
                "section,indicator,bloodType,component,weekStart,value",
                "stock,available,A_POS,PLASMA,,2")
                .contains("donations,total,,,,5", "expiry,rate,,,,", "campaigns,masked,,,,true");
        assertThat(written).isEmpty();
    }

    @Test
    void thePdfIsWrittenFromTheSameFiguresAndSaysWhenItWasGenerated() {
        when(dashboards.dashboard(Dataset.DEMO, SomeDashboard.FROM, SomeDashboard.TO, null))
                .thenReturn(SomeDashboard.of(Dataset.DEMO));

        Report report = reports.report(ReportFormat.PDF, Dataset.DEMO, SomeDashboard.FROM, SomeDashboard.TO);

        assertThat(report.fileName()).isEqualTo("yawar-indicadores-2090-02-20-2090-03-04.pdf");
        assertThat(report.contentType()).isEqualTo("application/pdf");
        assertThat(report.content()).containsExactly('%', 'P', 'D', 'F');
        assertThat(written).hasSize(1);
        assertThat(written.getFirst().dataset()).isEqualTo(Dataset.DEMO);
        assertThat(written.getFirst().generatedAt()).isEqualTo(NOW);
        assertThat(written.getFirst().rows()).isEqualTo(ReportRows.of(SomeDashboard.of(Dataset.DEMO))).hasSize(26);
    }

    @Test
    void whenTheDashboardCannotBeReadThereIsNoReport() {
        when(dashboards.dashboard(Dataset.REAL, SomeDashboard.FROM, SomeDashboard.TO, null))
                .thenThrow(new AnalyticsUnavailableException("down", null));

        assertThatThrownBy(() -> reports.report(ReportFormat.PDF, Dataset.REAL, SomeDashboard.FROM, SomeDashboard.TO))
                .isInstanceOf(AnalyticsUnavailableException.class);
        assertThat(written).isEmpty();
    }
}
