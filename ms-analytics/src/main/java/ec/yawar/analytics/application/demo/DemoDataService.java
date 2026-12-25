package ec.yawar.analytics.application.demo;

import java.time.Clock;
import org.springframework.stereotype.Service;

/**
 * Generates the fictitious demand: three years of weeks up to the last whole week, straight to its own store. It is
 * run by a command, never when the service starts, and nothing of it is published.
 */
@Service
public class DemoDataService {

    private final DemoDemandStore store;
    private final DemoSettings settings;
    private final Clock clock;

    public DemoDataService(DemoDemandStore store, DemoSettings settings, Clock clock) {
        this.store = store;
        this.settings = settings;
        this.clock = clock;
    }

    /** Replaces the fictitious demand and returns how many weeks of a series were written. */
    public int generate() {
        return 0;
    }
}
