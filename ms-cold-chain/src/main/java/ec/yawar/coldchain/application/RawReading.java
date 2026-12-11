package ec.yawar.coldchain.application;

import java.util.Objects;
import java.util.UUID;

/**
 * A temperature reading as it travels through the pipeline, before anyone interprets it: the fridge it belongs to
 * (the sensor id, sensor and fridge are 1:1) and the payload exactly as the sensor sent it. Parsing and validating
 * the payload belongs to the processor (YAW-243), not to the transport adapters.
 */
public record RawReading(UUID fridgeId, byte[] payload) {

    public RawReading {
        Objects.requireNonNull(fridgeId, "fridgeId");
        Objects.requireNonNull(payload, "payload");
    }
}
