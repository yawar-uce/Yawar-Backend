package ec.yawar.analytics.application.indicators;

import java.time.Duration;

/** How the indicators are served. Read on every use, so a change of configuration applies without a restart. */
public interface IndicatorsSettings {

    /** For how long an answer is given again to the same question instead of computing it; zero, never. */
    Duration cacheTtl();
}
