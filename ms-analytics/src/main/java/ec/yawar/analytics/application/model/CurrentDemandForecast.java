package ec.yawar.analytics.application.model;

import ec.yawar.analytics.application.indicators.DemandForecast;
import ec.yawar.analytics.application.indicators.IndicatorsSettings;
import ec.yawar.analytics.application.indicators.ShortMemory;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.Interval;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelSeries;
import java.util.Optional;
import java.util.OptionalDouble;
import org.springframework.stereotype.Service;

/**
 * What the hospitals are expected to ask for per week, according to the current model: the mean of its forecast
 * weeks. Without a model, or for a series with too little history, there is no number.
 */
@Service
public class CurrentDemandForecast implements DemandForecast {

    private final ModelStore store;
    /** The forecast is asked for once per series: it is read once and remembered as long as the indicators are. */
    private final ShortMemory<Dataset, Optional<CurrentForecast>> memory;

    public CurrentDemandForecast(ModelStore store, IndicatorsSettings settings) {
        this.store = store;
        this.memory = new ShortMemory<>(settings::cacheTtl, System::nanoTime);
    }

    @Override
    public OptionalDouble weeklyDemand(Dataset dataset, String bloodType, String component) {
        Optional<CurrentForecast> forecast = memory.get(dataset, () -> store.forecast(dataset));
        ModelSeries series = forecast.map(current -> current.model().series(bloodType, component)).orElse(null);
        if (series == null || series.forecast().status() != ForecastStatus.OK) {
            return OptionalDouble.empty();
        }
        return series.forecast().weeks().stream().mapToDouble(Interval::demand).average();
    }
}
