package ec.yawar.analytics.application.model;

import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.model.ForecastList;
import ec.yawar.analytics.domain.model.ModelPage;
import java.time.Clock;
import org.springframework.stereotype.Service;

/** What the current model says and which versions there have been. Reading never trains. */
@Service
public class ForecastService {

    private final ModelStore store;
    private final IndicatorsReader reader;
    private final Clock clock;

    public ForecastService(ModelStore store, IndicatorsReader reader, Clock clock) {
        this.store = store;
        this.reader = reader;
        this.clock = clock;
    }

    /**
     * @param bloodType only this blood type; null for all
     * @param component only this component; null for all
     * @throws ec.yawar.analytics.application.indicators.AnalyticsUnavailableException the database cannot answer now
     */
    public ForecastList forecasts(Dataset dataset, String bloodType, String component) {
        DataSpan span = reader.span(dataset);
        return ForecastList.of(dataset, span, store.forecast(dataset).orElse(null),
                Period.weekOf(Period.today(clock)), bloodType, component);
    }

    /**
     * @param page from 0
     * @param size versions per page
     * @throws ec.yawar.analytics.application.indicators.AnalyticsUnavailableException the database cannot answer now
     */
    public ModelPage models(Dataset dataset, int page, int size) {
        DataSpan span = reader.span(dataset);
        return ModelPage.of(dataset, span, store.current(dataset).orElse(null),
                store.versions(dataset, (long) page * size, size), page, size, store.count(dataset));
    }
}
