package ec.yawar.analytics.interfaces.rest;

import ec.yawar.analytics.application.model.ForecastService;
import ec.yawar.analytics.domain.forecast.DemandSeries;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.ForecastList;
import ec.yawar.analytics.domain.model.ModelPage;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The forecasts and the versions of the model, as docs/openapi/ms-analytics.yaml describes them. The roles are in the security configuration. */
@RestController
@RequestMapping("/api/v1/analytics")
class ForecastsController {

    private static final int MAX_PAGE = 10_000;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 50;

    private final ForecastService forecasts;

    ForecastsController(ForecastService forecasts) {
        this.forecasts = forecasts;
    }

    @GetMapping("/forecasts")
    ForecastList forecasts(@RequestParam(required = false) String bloodType,
            @RequestParam(required = false) String component, @RequestParam(required = false) String dataset) {
        Parameters parameters = new Parameters();
        String type = parameters.oneOf("bloodType", bloodType, DemandSeries.BLOOD_TYPES);
        String part = parameters.oneOf("component", component, DemandSeries.COMPONENTS);
        Dataset chosen = parameters.dataset(dataset);
        parameters.check();
        return forecasts.forecasts(chosen, type, part);
    }

    @GetMapping("/models")
    ModelPage models(@RequestParam(required = false) String dataset, @RequestParam(required = false) String page,
            @RequestParam(required = false) String size) {
        Parameters parameters = new Parameters();
        Dataset chosen = parameters.dataset(dataset);
        int number = parameters.integer("page", page, 0, MAX_PAGE, 0);
        int perPage = parameters.integer("size", size, 1, MAX_SIZE, DEFAULT_SIZE);
        parameters.check();
        return forecasts.models(chosen, number, perPage);
    }
}
