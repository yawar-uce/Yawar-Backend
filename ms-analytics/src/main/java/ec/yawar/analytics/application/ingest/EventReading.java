package ec.yawar.analytics.application.ingest;

import org.springframework.context.SmartLifecycle;

/** Reads the events of the network while the service runs: joins the source and the ingestion. */
public class EventReading implements SmartLifecycle {

    private final EventSource source;
    private final EventIngestion ingestion;

    public EventReading(EventSource source, EventIngestion ingestion) {
        this.source = source;
        this.ingestion = ingestion;
    }

    @Override
    public void start() {
        // Nothing yet.
    }

    @Override
    public void stop() {
        // Nothing yet.
    }

    @Override
    public boolean isRunning() {
        return false;
    }
}
