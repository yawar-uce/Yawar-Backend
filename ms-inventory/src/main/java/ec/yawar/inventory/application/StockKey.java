package ec.yawar.inventory.application;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** What a stock level is counted for: one site, one blood type, one component (RF-23). */
public record StockKey(UUID bankId, BloodType bloodType, Component component) {

    public StockKey {
        Objects.requireNonNull(bankId, "bankId");
        Objects.requireNonNull(bloodType, "bloodType");
        Objects.requireNonNull(component, "component");
    }

    /** The key a unit counts for; empty while its blood type is not confirmed (it is in no stock yet). */
    public static Optional<StockKey> of(BloodUnit unit) {
        return unit.bloodType() == null ? Optional.empty()
                : Optional.of(new StockKey(unit.bankId(), unit.bloodType(), unit.component()));
    }

    /** Aggregate id of the stock events: stable, readable, no personal data. */
    public String aggregateId() {
        return bankId + ":" + bloodType + ":" + component;
    }
}
