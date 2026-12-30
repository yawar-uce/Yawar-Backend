package ec.yawar.campaigns.application.port;

import java.util.UUID;

/**
 * The only form in which this service keeps a donor: a keyed hash of the id of ms-donors. The same donor always gives
 * the same key, and nobody without the secret can go from a key back to a donor or check a guess.
 */
public interface DonorKeys {

    String of(UUID donorId);
}
