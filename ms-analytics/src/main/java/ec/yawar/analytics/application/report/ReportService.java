package ec.yawar.analytics.application.report;

import ec.yawar.analytics.application.indicators.DashboardService;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.report.ReportFormat;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.stereotype.Service;

/** The figures of the dashboard as a file. */
@Service
public class ReportService {

    public ReportService(DashboardService dashboards, PdfWriter pdf, Clock clock) {
    }

    public Report report(ReportFormat format, Dataset dataset, LocalDate from, LocalDate to) {
        return new Report("", "", new byte[0]);
    }
}
