package ec.yawar.inventory.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Blood component of a unit and its shelf life, which fixes the expiry at collection (Factory rule of YAW-DOC-07 §9:
 * a unit without a consistent expiry cannot exist). ASSUMPTION: the documents name the rule but give no numbers; these
 * are the usual storage times (whole blood 35 days, red cells 42 days, plasma frozen 1 year, platelets 5 days).
 */
public enum Component {
    WHOLE_BLOOD(Duration.ofDays(35)),
    RBC(Duration.ofDays(42)),
    PLASMA(Duration.ofDays(365)),
    PLATELETS(Duration.ofDays(5));

    private final Duration shelfLife;

    Component(Duration shelfLife) {
        this.shelfLife = shelfLife;
    }

    public Duration shelfLife() {
        return shelfLife;
    }

    /** The instant from which a unit of this component, collected at {@code collectedAt}, is expired. */
    public Instant expiresAt(Instant collectedAt) {
        return Objects.requireNonNull(collectedAt, "collectedAt").plus(shelfLife);
    }
}
