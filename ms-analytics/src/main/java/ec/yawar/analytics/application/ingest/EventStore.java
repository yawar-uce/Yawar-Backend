package ec.yawar.analytics.application.ingest;

import ec.yawar.analytics.domain.event.StoredEvent;
import java.util.List;

/** Where the history is kept. */
public interface EventStore {

    /**
     * Writes the events and returns only after the database confirmed them. Writing the same event again is not an
     * error: it counts once.
     *
     * @throws StoreUnavailableException the database cannot take them now; nothing can be said about any of them
     * @throws StoreRejectedException    the database will never take these events as they are
     */
    void store(List<StoredEvent> events);
}
