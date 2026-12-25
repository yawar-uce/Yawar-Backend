package ec.yawar.analytics.interfaces.rest;

import ec.yawar.analytics.application.indicators.DashboardService;
import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.Dataset;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The dashboard, as docs/openapi/ms-analytics.yaml describes it. The roles are in the security configuration. */
@RestController
@RequestMapping("/api/v1/analytics")
class IndicatorsController {

    private final DashboardService dashboards;

    IndicatorsController(DashboardService dashboards) {
        this.dashboards = dashboards;
    }

    @GetMapping("/dashboard")
    Dashboard dashboard() {
        return dashboards.dashboard(Dataset.REAL, null, null, null);
    }
}
