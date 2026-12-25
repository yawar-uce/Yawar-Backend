package ec.yawar.analytics.application.model;

import ec.yawar.analytics.application.indicators.DemandForecast;
import ec.yawar.analytics.application.indicators.IndicatorsSettings;
import ec.yawar.analytics.domain.indicators.Dataset;
import java.util.OptionalDouble;

/** What the hospitals are expected to ask for per week, according to the current model. Not in use yet. */
public class CurrentDemandForecast implements DemandForecast {

    public CurrentDemandForecast(ModelStore store, IndicatorsSettings settings) {
        // Nothing yet.
    }

    @Override
    public OptionalDouble weeklyDemand(Dataset dataset, String bloodType, String component) {
        return OptionalDouble.empty();
    }
}
