package ec.yawar.inventory.application;

import java.time.Duration;
import java.util.Objects;

/**
 * Settings of the use cases ({@code yawar.inventory.*}), handed over by the configuration adapter so that the
 * application layer does not read properties itself.
 *
 * @param reservationTtl  how long a confirmed reservation holds its units before it is released (30 min, §7.3.3)
 * @param coldChainAction what an excursion beyond the allowed time does to the units of the fridge
 * @param expiringWindow  "about to expire": units that expire within this time from now
 * @param batchSize       rows a job takes per transaction
 */
public record InventorySettings(Duration reservationTtl, ColdChainAction coldChainAction, Duration expiringWindow,
        int batchSize) {

    public enum ColdChainAction { QUARANTINE, DISCARD }

    public InventorySettings {
        Objects.requireNonNull(reservationTtl, "reservationTtl");
        Objects.requireNonNull(coldChainAction, "coldChainAction");
        Objects.requireNonNull(expiringWindow, "expiringWindow");
        if (reservationTtl.isNegative() || reservationTtl.isZero()) {
            throw new IllegalArgumentException("reservationTtl must be positive");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be at least 1");
        }
    }
}
