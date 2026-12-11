package ec.yawar.coldchain.application;

/**
 * Outbound port to the reading stream (Kafka {@code coldchain.readings}, key = fridgeId, so all readings of a fridge
 * stay in order in one partition).
 */
public interface ReadingStream {

    /**
     * Publishes the reading and waits for the broker's acknowledgement of all in-sync replicas.
     *
     * @throws ReadingStreamUnavailableException if the broker did not acknowledge within the time limit
     */
    void publish(RawReading reading);
}
