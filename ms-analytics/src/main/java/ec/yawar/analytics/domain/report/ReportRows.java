package ec.yawar.analytics.domain.report;

import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.Stock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Every figure of a dashboard, one per row, in the order of the dashboard. Nothing is computed again here. */
public final class ReportRows {

    /** How each figure is called in Spanish, by {@code section.indicator}. */
    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("stock.available", "Existencias · disponibles"),
            Map.entry("stock.reserved", "Existencias · reservadas"),
            Map.entry("stock.unknownUnits", "Existencias · unidades sin datos completos"),
            Map.entry("donations.total", "Donaciones · total"),
            Map.entry("donations.byWeek", "Donaciones · semana"),
            Map.entry("expiry.expired", "Caducidad · unidades caducadas"),
            Map.entry("expiry.ended", "Caducidad · unidades que terminaron su vida"),
            Map.entry("expiry.rate", "Caducidad · tasa"),
            Map.entry("demand.requests", "Demanda · solicitudes"),
            Map.entry("demand.units", "Demanda · unidades pedidas"),
            Map.entry("demand.byWeek", "Demanda · semana"),
            Map.entry("demand.delivered", "Demanda · solicitudes entregadas"),
            Map.entry("demand.medianHoursToDelivery", "Demanda · mediana de horas hasta la entrega"),
            Map.entry("demand.p90HoursToDelivery", "Demanda · percentil 90 de horas hasta la entrega"),
            Map.entry("alerts.stockCritical", "Alertas · stock crítico"),
            Map.entry("alerts.excursions", "Alertas · excursiones de temperatura"),
            Map.entry("campaigns.launched", "Campañas · lanzadas"),
            Map.entry("campaigns.closed", "Campañas · cerradas"),
            Map.entry("campaigns.invited", "Campañas · donantes invitados"),
            Map.entry("campaigns.appointments", "Campañas · citas"),
            Map.entry("campaigns.donations", "Campañas · donaciones"),
            Map.entry("campaigns.masked", "Campañas · algún total oculto por ser menor que 5"));

    private ReportRows() {
    }

    public static List<ReportRow> of(Dashboard dashboard) {
        List<ReportRow> rows = new ArrayList<>();
        for (Stock.Level level : dashboard.stock().items()) {
            rows.add(new ReportRow("stock", "available", level.bloodType(), level.component(), null,
                    text(level.available())));
            rows.add(new ReportRow("stock", "reserved", level.bloodType(), level.component(), null,
                    text(level.reserved())));
        }
        rows.add(row("stock", "unknownUnits", null, dashboard.stock().unknownUnits()));
        rows.add(row("donations", "total", null, dashboard.donations().total()));
        dashboard.donations().byWeek()
                .forEach(week -> rows.add(row("donations", "byWeek", week.weekStart(), week.count())));
        rows.add(row("expiry", "expired", null, dashboard.expiry().expired()));
        rows.add(row("expiry", "ended", null, dashboard.expiry().ended()));
        rows.add(row("expiry", "rate", null, dashboard.expiry().rate()));
        rows.add(row("demand", "requests", null, dashboard.demand().requests()));
        rows.add(row("demand", "units", null, dashboard.demand().units()));
        dashboard.demand().byWeek().forEach(week -> rows.add(row("demand", "byWeek", week.weekStart(), week.units())));
        rows.add(row("demand", "delivered", null, dashboard.demand().delivered()));
        rows.add(row("demand", "medianHoursToDelivery", null, dashboard.demand().medianHoursToDelivery()));
        rows.add(row("demand", "p90HoursToDelivery", null, dashboard.demand().p90HoursToDelivery()));
        rows.add(row("alerts", "stockCritical", null, dashboard.alerts().stockCritical()));
        rows.add(row("alerts", "excursions", null, dashboard.alerts().excursions()));
        rows.add(row("campaigns", "launched", null, dashboard.campaigns().launched()));
        rows.add(row("campaigns", "closed", null, dashboard.campaigns().closed()));
        rows.add(row("campaigns", "invited", null, dashboard.campaigns().invited()));
        rows.add(row("campaigns", "appointments", null, dashboard.campaigns().appointments()));
        rows.add(row("campaigns", "donations", null, dashboard.campaigns().donations()));
        rows.add(row("campaigns", "masked", null, dashboard.campaigns().masked()));
        return rows;
    }

    /** What a row is called in Spanish, with its blood type and component or its week when it has them. */
    public static String label(ReportRow row) {
        StringBuilder label = new StringBuilder(LABELS.get(row.section() + "." + row.indicator()));
        if (row.bloodType() != null) {
            label.append(" · ").append(row.bloodType()).append(' ').append(row.component());
        }
        if (row.weekStart() != null) {
            label.append(" del ").append(row.weekStart());
        }
        return label.toString();
    }

    private static ReportRow row(String section, String indicator, LocalDate weekStart, Object value) {
        return new ReportRow(section, indicator, null, null, weekStart, text(value));
    }

    /** As the dashboard says it in JSON: a null is nothing, not a zero. */
    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
