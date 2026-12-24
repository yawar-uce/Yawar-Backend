package ec.yawar.notifications.infrastructure.messaging;

import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.domain.message.Audience;
import ec.yawar.notifications.domain.message.Kind;
import ec.yawar.notifications.domain.message.Order;
import ec.yawar.notifications.domain.message.StockAlert;
import ec.yawar.notifications.domain.message.Texts;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Tells the staff about critical stocks, and each hospital about its requests. */
@Component
class StaffEventsConsumer extends BaseConsumer {

    static final String QUEUE = "notifications.staff";
    static final String STOCK_CRITICAL = "inventory.stock.critical";
    static final Map<String, Kind> REQUESTS = Map.of(
            "distribution.request.reserved", Kind.REQUEST_RESERVED,
            "distribution.request.dispatched", Kind.REQUEST_DISPATCHED,
            "distribution.request.delivered", Kind.REQUEST_DELIVERED,
            "distribution.request.rejected", Kind.REQUEST_REJECTED,
            "distribution.request.cancelled", Kind.REQUEST_CANCELLED,
            "distribution.request.failed", Kind.REQUEST_FAILED);

    private final Messages messages;

    StaffEventsConsumer(ConsumerSupport support, Messages messages) {
        super(support);
        this.messages = messages;
    }

    @Override
    public String queue() {
        return QUEUE;
    }

    @Override
    protected void handle(Envelope envelope) {
        Payload payload = Payload.of(envelope);
        if (STOCK_CRITICAL.equals(envelope.eventType())) {
            messages.stockIsCritical(envelope.eventId().toString(), payload.id("bankId"), new StockAlert(
                    payload.text("bloodType"), payload.text("component"), payload.number("available"),
                    payload.number("minimum")));
            return;
        }
        Kind step = REQUESTS.get(envelope.eventType());
        if (step == null) {
            throw payload.invalid("eventType");
        }
        Order order = new Order(payload.id("requestId"), payload.text("bloodType"), payload.text("component"),
                payload.number("quantity"));
        Audience hospital = Audience.hospital(payload.text("hospitalCode"));
        // ms-distribution can repeat a reservation in another event: the pair is what makes it new.
        String source = step == Kind.REQUEST_RESERVED
                ? "reserved:" + order.requestId() + ":" + payload.id("reservationId") : envelope.eventId().toString();
        messages.toStaff(source, step == Kind.REQUEST_FAILED ? List.of(hospital, Audience.role("logistics"))
                : List.of(hospital), Texts.request(step, order));
    }
}
