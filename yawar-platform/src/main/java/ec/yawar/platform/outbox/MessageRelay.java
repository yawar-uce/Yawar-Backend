package ec.yawar.platform.outbox;

/**
 * Publishes the pending messages of an outbox. {@link OutboxRelay} reads them from PostgreSQL; a service on another
 * database brings its own implementation and {@link PlatformScheduler} runs it the same way.
 */
public interface MessageRelay {

    /** Fails fast when publisher confirms or returns are off: without them a lost message would count as sent. */
    void verifyPublisherConfirms();

    /**
     * Publishes one batch.
     *
     * @return number of messages marked as published
     */
    int relayOnce();
}
