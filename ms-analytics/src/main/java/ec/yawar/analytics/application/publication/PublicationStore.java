package ec.yawar.analytics.application.publication;

import ec.yawar.analytics.domain.publication.Publication;
import java.time.Instant;
import java.util.List;

/**
 * Where what has to be published waits. Every method throws
 * {@link ec.yawar.analytics.application.indicators.AnalyticsUnavailableException} when the database cannot answer now.
 */
public interface PublicationStore {

    /**
     * Keeps a message to be published. One already kept with that id stays as it is, published or not.
     *
     * @return true when it was new
     */
    boolean add(Publication publication);

    /** Those the broker has not confirmed yet, the oldest first, {@code limit} at most. */
    List<Publication> pending(int limit);

    /** Marks a message as published. Doing it again changes nothing. */
    void published(Publication publication, Instant at);
}
