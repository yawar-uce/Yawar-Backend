package ec.yawar.analytics.application.indicators;

import ec.yawar.analytics.domain.indicators.Dataset;
import java.util.OptionalDouble;

/** What the hospitals are expected to ask for. */
public interface DemandForecast {

    /** Units per week of that blood type and component; empty when there is no forecast (too little history). */
    OptionalDouble weeklyDemand(Dataset dataset, String bloodType, String component);
}
