package ec.yawar.analytics.infrastructure.forecast;

import ec.yawar.analytics.application.indicators.DemandForecast;
import ec.yawar.analytics.domain.indicators.Dataset;
import java.util.OptionalDouble;
import org.springframework.stereotype.Component;

/** Until the service computes forecasts there is none: every reader gets "too little history". */
@Component
class NoForecastYet implements DemandForecast {

    @Override
    public OptionalDouble weeklyDemand(Dataset dataset, String bloodType, String component) {
        return OptionalDouble.empty();
    }
}
