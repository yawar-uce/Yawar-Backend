package ec.yawar.analytics.domain.report;

import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import java.time.Instant;
import java.util.List;

/** What a report says, whatever the file type. */
public record ReportDocument(Dataset dataset, Period period, Instant generatedAt, List<ReportRow> rows) {

    public ReportDocument {
        rows = List.copyOf(rows);
    }

    public static ReportDocument of(Dashboard dashboard, Instant generatedAt) {
        return new ReportDocument(dashboard.dataset(), dashboard.period(), generatedAt, List.of());
    }

    public String title() {
        return "";
    }

    public List<String> heading() {
        return List.of();
    }

    public String mark() {
        return null;
    }

    public List<String> lines() {
        return List.of();
    }

    public String fileName(ReportFormat format) {
        return "";
    }
}
