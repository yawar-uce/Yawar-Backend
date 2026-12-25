package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.ingest.EventStore;
import ec.yawar.analytics.domain.event.StoredEvent;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** The history in the table {@code events} of ClickHouse. */
@Component
public class ClickHouseEventStore implements EventStore {

    private final ClickHouse clickHouse;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ClickHouseEventStore(ClickHouse clickHouse, ObjectMapper mapper, Clock clock) {
        this.clickHouse = clickHouse;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    public void store(List<StoredEvent> events) {
        // Nothing yet.
    }
}
