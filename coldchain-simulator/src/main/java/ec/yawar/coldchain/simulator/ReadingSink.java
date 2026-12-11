package ec.yawar.coldchain.simulator;

import java.util.UUID;

/** Where the readings go: the MQTT broker in a run, a recorder in a test. */
public interface ReadingSink extends AutoCloseable {

    /** Publishes one reading of the sensor of that fridge; returns when the broker has taken it. */
    void publish(UUID fridgeId, String payload) throws Exception;

    @Override
    default void close() throws Exception {
    }
}
