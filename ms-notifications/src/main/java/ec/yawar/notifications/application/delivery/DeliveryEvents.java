package ec.yawar.notifications.application.delivery;

/** Port to tell the other services how a message ended: ids, channel and template only. */
public interface DeliveryEvents {

    void sent(Delivery delivery);

    void failed(Delivery delivery, String error);
}
