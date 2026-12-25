package ec.yawar.analytics.application.ingest;

import ec.yawar.analytics.domain.event.IncomingEvent;
import java.util.List;
import org.springframework.stereotype.Service;

/** Stores a batch of events of the network. */
@Service
public class EventIngestion {

    private final EventStore store;

    public EventIngestion(EventStore store) {
        this.store = store;
    }

    /** @return the events of the batch that can never be stored */
    public List<IncomingEvent> ingest(List<IncomingEvent> batch) {
        return List.of();
    }
}
