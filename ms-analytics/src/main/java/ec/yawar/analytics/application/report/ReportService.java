package ec.yawar.analytics.application.report;

import ec.yawar.analytics.application.indicators.DashboardService;
import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.report.Csv;
import ec.yawar.analytics.domain.report.ReportDocument;
import ec.yawar.analytics.domain.report.ReportFormat;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.stereotype.Service;

/**
 * The figures of the dashboard as a file. It asks the dashboard itself, so a report and the dashboard of the same
 * period and dataset cannot say different figures.
 */
@Service
public class ReportService {

    private final DashboardService dashboards;
    private final PdfWriter pdf;
    private final Clock clock;

    public ReportService(DashboardService dashboards, PdfWriter pdf, Clock clock) {
        this.dashboards = dashboards;
        this.pdf = pdf;
        this.clock = clock;
    }

    /**
     * @throws ec.yawar.analytics.domain.indicators.InvalidPeriodException the dates do not make a period
     * @throws ec.yawar.analytics.application.indicators.AnalyticsUnavailableException the history cannot be read now
     */
    public Report report(ReportFormat format, Dataset dataset, LocalDate from, LocalDate to) {
        Dashboard dashboard = dashboards.dashboard(dataset, from, to, null);
        ReportDocument document = ReportDocument.of(dashboard, clock.instant());
        byte[] content = switch (format) {
            case CSV -> Csv.of(document.rows()).getBytes(StandardCharsets.UTF_8);
            case PDF -> pdf.write(document);
        };
        return new Report(document.fileName(format), format.contentType(), content);
    }
}
