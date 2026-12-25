package ec.yawar.analytics.domain.indicators;

import java.util.List;

/**
 * The stock as it is now.
 *
 * @param items        one per blood type and component with units, sorted by both
 * @param unknownUnits units heard of only in part (their blood type, their component or their expiry is not known):
 *                     they are in no item. Unknown is not zero
 */
public record Stock(List<Level> items, long unknownUnits) {

    public Stock {
        items = List.copyOf(items);
    }

    /**
     * @param available AVAILABLE units that have not expired
     * @param reserved  units held for a request
     */
    public record Level(String bloodType, String component, long available, long reserved) {
    }

    public static Stock empty() {
        return new Stock(List.of(), 0);
    }
}
