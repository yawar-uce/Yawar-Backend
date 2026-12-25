package ec.yawar.analytics.application.publication;

import ec.yawar.analytics.domain.publication.Publication;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What waits to be published, in memory, for the tests of the services. */
public class InMemoryPublications implements PublicationStore {

    public final Map<UUID, Publication> kept = new LinkedHashMap<>();
    public final Map<UUID, Instant> publishedAt = new LinkedHashMap<>();
    /** When set, every call fails with it. */
    public RuntimeException failure;
    /** When set, marking a message as published fails with it once. */
    public RuntimeException failureOfTheMark;

    private void check() {
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public synchronized boolean add(Publication publication) {
        check();
        return kept.putIfAbsent(publication.eventId(), publication) == null;
    }

    @Override
    public synchronized List<Publication> pending(int limit) {
        check();
        return kept.values().stream().filter(publication -> !publishedAt.containsKey(publication.eventId()))
                .sorted(Comparator.comparing(Publication::occurredAt).thenComparing(Publication::eventId))
                .limit(limit).toList();
    }

    @Override
    public synchronized void published(Publication publication, Instant at) {
        check();
        if (failureOfTheMark != null) {
            RuntimeException once = failureOfTheMark;
            failureOfTheMark = null;
            throw once;
        }
        publishedAt.putIfAbsent(publication.eventId(), at);
    }
}
