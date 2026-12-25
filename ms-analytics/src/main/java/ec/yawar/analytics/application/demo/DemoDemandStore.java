package ec.yawar.analytics.application.demo;

import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import java.util.List;

/** Where the fictitious demand is kept: apart from the history of the network, and never published. */
public interface DemoDemandStore {

    /** Leaves exactly these weeks as the fictitious demand, whatever was there before. */
    void replaceWith(List<WeeklyDemand> demand, long seed);
}
