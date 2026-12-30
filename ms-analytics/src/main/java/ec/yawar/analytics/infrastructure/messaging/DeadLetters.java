package ec.yawar.analytics.infrastructure.messaging;

import org.springframework.amqp.core.Message;

/** Where a message that can never be stored is put aside, for a person to look at. */
@FunctionalInterface
public interface DeadLetters {

    /**
     * Moves the message there as it came.
     *
     * @param why the reason, without any part of the message
     * @return false when it is not known to be there; the message must then not be acknowledged
     */
    boolean putAside(Message message, String why);
}
