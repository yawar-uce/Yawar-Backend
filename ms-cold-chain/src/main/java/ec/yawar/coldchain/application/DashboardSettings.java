package ec.yawar.coldchain.application;

import java.time.Duration;

/**
 * Tunables of the dashboard.
 *
 * @param staleAfter how old the last reading of a fridge may be before the sensor counts as silent (RF-31). ASSUMPTION:
 *                   the documents say "3 intervals" and the interval is the sensor's own, so the limit is
 *                   configuration (default one minute, a dozen intervals of the simulator) and not a constant.
 */
public record DashboardSettings(Duration staleAfter) {

    public static final Duration MIN_STALE_AFTER = Duration.ofSeconds(10);
    public static final Duration MAX_STALE_AFTER = Duration.ofDays(1);

    public DashboardSettings {
        if (staleAfter == null || staleAfter.compareTo(MIN_STALE_AFTER) < 0
                || staleAfter.compareTo(MAX_STALE_AFTER) > 0) {
            throw new IllegalArgumentException("stale-after must be between 10 s and 1 day");
        }
    }
}
