package ec.yawar.analytics.application.ingest;

import org.springframework.context.SmartLifecycle;

/** Reads the events of the network while the service runs: joins the source and the ingestion. */
public class EventReading implements SmartLifecycle {

    private final EventSource source;
    private final EventIngestion ingestion;
    private volatile boolean running;

    public EventReading(EventSource source, EventIngestion ingestion) {
        this.source = source;
        this.ingestion = ingestion;
    }

    @Override
    public synchronized void start() {
        if (!running) {
            source.deliverTo(ingestion::ingest);
            running = true;
        }
    }

    @Override
    public synchronized void stop() {
        if (running) {
            source.stop();
            running = false;
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
