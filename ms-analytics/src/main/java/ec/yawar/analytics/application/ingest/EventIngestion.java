package ec.yawar.analytics.application.ingest;

import ec.yawar.analytics.domain.event.AllowedFields;
import ec.yawar.analytics.domain.event.IncomingEvent;
import ec.yawar.analytics.domain.event.StoredEvent;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Stores a batch of events of the network: of each one, its envelope and the members of the payload allowed for its
 * type. The whole batch goes to the store in one write.
 *
 * <p>An event that can never be stored does not stop the others: it is given back to the caller, which puts it aside.
 * When the store refuses a batch, the events are written one by one to find which one it is. When the store is not
 * available nothing is given back: {@link StoreUnavailableException} leaves the method and the whole batch must come
 * again; what was already written is then written twice and counts once.
 */
@Service
public class EventIngestion {

    private static final Logger log = LoggerFactory.getLogger(EventIngestion.class);

    private final AllowedFields allowed = AllowedFields.ofTheNetwork();
    private final EventStore store;

    public EventIngestion(EventStore store) {
        this.store = store;
    }

    /** @return the events of the batch that can never be stored */
    public List<IncomingEvent> ingest(List<IncomingEvent> batch) {
        List<IncomingEvent> never = new ArrayList<>();
        List<IncomingEvent> storable = new ArrayList<>();
        for (IncomingEvent event : batch) {
            if (event.storable()) {
                storable.add(event);
            } else {
                log.warn("Event {} of type {} is dated outside the history and is put aside", event.eventId(),
                        event.eventType());
                never.add(event);
            }
        }
        if (storable.isEmpty()) {
            return never;
        }
        List<StoredEvent> kept = storable.stream().map(allowed::keep).toList();
        try {
            store.store(kept);
        } catch (StoreRejectedException refused) {
            for (int i = 0; i < kept.size(); i++) {
                try {
                    store.store(List.of(kept.get(i)));
                } catch (StoreRejectedException alone) {
                    log.warn("Event {} of type {} is refused by the history and is put aside", kept.get(i).eventId(),
                            kept.get(i).eventType());
                    never.add(storable.get(i));
                }
            }
        }
        return never;
    }
}
