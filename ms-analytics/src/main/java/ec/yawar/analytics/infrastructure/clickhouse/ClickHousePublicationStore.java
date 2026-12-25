package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.publication.PublicationStore;
import ec.yawar.analytics.domain.publication.Publication;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

/** What waits to be published, in ClickHouse. */
@Component
public class ClickHousePublicationStore implements PublicationStore {

    @Override
    public boolean add(Publication publication) {
        return false;
    }

    @Override
    public List<Publication> pending(int limit) {
        return List.of();
    }

    @Override
    public void published(Publication publication, Instant at) {
        // Nothing yet.
    }
}
