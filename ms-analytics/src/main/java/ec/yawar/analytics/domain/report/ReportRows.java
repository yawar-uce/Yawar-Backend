package ec.yawar.analytics.domain.report;

import ec.yawar.analytics.domain.indicators.Dashboard;
import java.util.List;

/** Every figure of a dashboard, one per row. */
public final class ReportRows {

    private ReportRows() {
    }

    public static List<ReportRow> of(Dashboard dashboard) {
        return List.of();
    }

    /** What a row is called in Spanish. */
    public static String label(ReportRow row) {
        return "";
    }
}
