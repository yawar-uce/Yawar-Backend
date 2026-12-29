package ec.yawar.platform.outbox;

/**
 * Deletes what the outbox and the inbox no longer need. {@link Housekeeping} does it in PostgreSQL; a service on
 * another database brings its own implementation and {@link PlatformScheduler} runs it the same way.
 */
public interface Purge {

    /** @return entries deleted; 0 when another replica is purging */
    int purge();
}
