package ec.yawar.analytics.application.ingest;

import ec.yawar.analytics.domain.event.IncomingEvent;
import java.util.List;

/** What takes the batches an {@link EventSource} reads. */
@FunctionalInterface
public interface EventSink {

    /**
     * Takes a batch. When it returns, every event of the batch is either stored or in the answer.
     *
     * @return the events of the batch that can never be stored
     * @throws StoreUnavailableException nothing can be said about the batch: it must come again
     */
    List<IncomingEvent> accept(List<IncomingEvent> batch);
}
