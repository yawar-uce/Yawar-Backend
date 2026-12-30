package ec.yawar.analytics.interfaces.rest;

import ec.yawar.analytics.application.indicators.DashboardService;
import ec.yawar.analytics.application.indicators.ExpiryRiskService;
import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.ExpiryRisk;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The dashboard and the expiry risk, as docs/openapi/ms-analytics.yaml describes them. The roles are in the security configuration. */
@RestController
@RequestMapping("/api/v1/analytics")
class IndicatorsController {

    private final DashboardService dashboards;
    private final ExpiryRiskService expiryRisks;

    IndicatorsController(DashboardService dashboards, ExpiryRiskService expiryRisks) {
        this.dashboards = dashboards;
        this.expiryRisks = expiryRisks;
    }

    @GetMapping("/dashboard")
    Dashboard dashboard(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String pointId, @RequestParam(required = false) String dataset) {
        Parameters parameters = new Parameters();
        LocalDate first = parameters.date("from", from);
        LocalDate last = parameters.date("to", to);
        UUID point = parameters.uuid("pointId", pointId);
        Dataset chosen = parameters.dataset(dataset);
        parameters.check();
        return dashboards.dashboard(chosen, first, last, point);
    }

    @GetMapping("/expiry-risk")
    ExpiryRisk expiryRisk(@RequestParam(required = false) String dataset) {
        Parameters parameters = new Parameters();
        Dataset chosen = parameters.dataset(dataset);
        parameters.check();
        return expiryRisks.expiryRisk(chosen);
    }
}
