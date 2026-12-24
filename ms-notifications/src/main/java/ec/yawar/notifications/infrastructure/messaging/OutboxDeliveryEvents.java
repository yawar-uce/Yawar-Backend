package ec.yawar.notifications.infrastructure.messaging;

import ec.yawar.notifications.application.delivery.Delivery;
import ec.yawar.notifications.application.delivery.DeliveryEvents;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.message.Kind;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Publishes the end of each delivery through the outbox, in the transaction that records it. */
@Component
class OutboxDeliveryEvents implements DeliveryEvents {

    static final String SENT = "notifications.notification.sent";
    static final String FAILED = "notifications.notification.failed";

    private final Outbox outbox;

    OutboxDeliveryEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    record Sent(UUID deliveryId, UUID notificationId, UUID donorId, Channel channel, Kind template) {
    }

    record Failed(UUID deliveryId, UUID notificationId, UUID donorId, Channel channel, Kind template,
            String errorCode) {
    }

    @Override
    public void sent(Delivery d) {
        publish(SENT, d, new Sent(d.id(), d.notificationId(), d.donorId(), d.channel(), d.message().kind()));
    }

    @Override
    public void failed(Delivery d, String error) {
        publish(FAILED, d, new Failed(d.id(), d.notificationId(), d.donorId(), d.channel(), d.message().kind(),
                error));
    }

    /** A delivery ends once, so its version is always 1. */
    private void publish(String type, Delivery delivery, Object payload) {
        outbox.append(OutboxMessage.event(type, "delivery", delivery.id().toString(), 1, payload));
    }
}
