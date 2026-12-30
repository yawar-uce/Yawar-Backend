package ec.yawar.analytics.application.publication;

import ec.yawar.analytics.domain.publication.Publication;

/** Sends a message to the other services. */
public interface EventPublisher {

    /**
     * Returns only when the broker confirmed that it has the message.
     *
     * @throws PublicationFailedException it did not, or nobody knows: the message has to be sent again
     */
    void publish(Publication publication);
}
