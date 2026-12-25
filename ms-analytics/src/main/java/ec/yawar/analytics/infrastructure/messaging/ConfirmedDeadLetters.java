package ec.yawar.analytics.infrastructure.messaging;

import java.time.Duration;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

/** The dead letter queue of the events, {@code analytics.events.dlq}. */
class ConfirmedDeadLetters implements DeadLetters {

    ConfirmedDeadLetters(ConnectionFactory connectionFactory, Duration confirmTimeout) {
    }

    @Override
    public boolean putAside(Message message, String why) {
        return false;
    }
}
