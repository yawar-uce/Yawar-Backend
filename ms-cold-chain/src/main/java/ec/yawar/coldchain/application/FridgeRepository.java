package ec.yawar.coldchain.application;

import ec.yawar.coldchain.domain.Fridge;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Outbound port to the registered fridges. */
public interface FridgeRepository {

    /**
     * Stores the fridge unless the key already registered one. The same key with the same definition returns the
     * stored fridge ({@code created = false}); the same key with another definition, or a label already used in the
     * location, is refused.
     *
     * @throws FridgeErrors.IdempotencyKeyReusedException the key belongs to a different fridge
     * @throws FridgeErrors.DuplicateFridgeException      another fridge of the location has that label
     */
    Registration register(Fridge fridge, String idempotencyKey);

    Optional<Fridge> find(UUID id);

    record Registration(Fridge fridge, Instant createdAt, boolean created) {
    }
}
