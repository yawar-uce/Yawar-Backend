package ec.yawar.analytics.application.ingest;

/**
 * Where the events of the network are read from. Today it is a queue of RabbitMQ; RF-32 says Kafka, and the day it is,
 * only the adapter behind this port changes.
 *
 * <p>What every source must keep, whatever it reads from:
 * <ul>
 *   <li>batches of a bounded size, handed over after a bounded wait;</li>
 *   <li>a batch is confirmed to the source only after the sink returned, so what was not stored comes again;</li>
 *   <li>what is not an event, and what the sink gives back, is put aside alone and the rest goes on;</li>
 *   <li>when the sink says the store is not available, nothing is confirmed and the source waits before it reads
 *       again.</li>
 * </ul>
 */
public interface EventSource {

    /** Starts reading and hands every batch to the sink. */
    void deliverTo(EventSink sink);

    /** Stops reading. What was not confirmed will be read again. */
    void stop();
}
