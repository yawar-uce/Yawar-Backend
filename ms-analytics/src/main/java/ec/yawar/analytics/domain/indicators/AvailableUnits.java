package ec.yawar.analytics.domain.indicators;

import java.time.Instant;
import java.util.List;

/**
 * The AVAILABLE units of one blood type and component that have not expired.
 *
 * @param expiries when each of them expires, in any order
 */
public record AvailableUnits(String bloodType, String component, List<Instant> expiries) {

    public AvailableUnits {
        expiries = List.copyOf(expiries);
    }
}
