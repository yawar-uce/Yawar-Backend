package ec.yawar.analytics.application.model;

import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.model.ForecastList;
import ec.yawar.analytics.domain.model.ModelPage;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;

/** What the current model says and which versions there have been. */
@Service
public class ForecastService {

    private static final LocalDate NEVER = LocalDate.EPOCH;

    public ForecastService(ModelStore store, IndicatorsReader reader, Clock clock) {
        // Nothing yet.
    }

    public ForecastList forecasts(Dataset dataset, String bloodType, String component) {
        return new ForecastList(dataset, new Period(NEVER, NEVER), null, null, null, null, List.of());
    }

    public ModelPage models(Dataset dataset, int page, int size) {
        return new ModelPage(dataset, null, null, null, List.of(), 0, 0, 0, 0);
    }
}
