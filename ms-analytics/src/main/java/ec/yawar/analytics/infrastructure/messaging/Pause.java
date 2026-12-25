package ec.yawar.analytics.infrastructure.messaging;

import java.time.Duration;

/** The wait of the reader when the batch could not be stored. */
@FunctionalInterface
public interface Pause {

    void of(Duration time) throws InterruptedException;
}
