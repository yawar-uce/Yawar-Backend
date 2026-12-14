package ec.yawar.coldchain.application;

import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * A temperature reading as it travels through the pipeline, before anyone interprets it: the fridge it belongs to
 * (the sensor id, sensor and fridge are 1:1) and the payload exactly as the sensor sent it. Parsing and validating
 * the payload belongs to the processor (YAW-243), not to the transport adapters.
 *
 * <p>Two readings are equal when the fridge and the bytes of the payload are equal: a record compares an array by
 * reference, so the three methods are written here.
 */
public record RawReading(UUID fridgeId, byte[] payload) {

    public RawReading {
        Objects.requireNonNull(fridgeId, "fridgeId");
        Objects.requireNonNull(payload, "payload");
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RawReading that && fridgeId.equals(that.fridgeId) && Arrays.equals(payload, that.payload);
    }

    @Override
    public int hashCode() {
        return 31 * fridgeId.hashCode() + Arrays.hashCode(payload);
    }

    /** The size of the payload, not its bytes: a log line stays short. */
    @Override
    public String toString() {
        return "RawReading[fridgeId=" + fridgeId + ", payload=" + payload.length + " bytes]";
    }
}
