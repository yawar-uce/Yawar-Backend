package ec.yawar.notifications.application.delivery;

import ec.yawar.notifications.domain.contact.Channel;

/** Port to a way of reaching a person outside the app. It answers with an outcome and never with an exception. */
public interface NotificationChannel {

    Channel channel();

    /** @param text the whole message, with its link at the end */
    Outcome send(String address, String title, String text);
}
