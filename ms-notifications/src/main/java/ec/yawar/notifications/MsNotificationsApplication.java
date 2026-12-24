package ec.yawar.notifications;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ms-notifications (YAW-DOC-07 §7.3.6): turns domain events into messages, by Telegram or email for donors and in the
 * in-app inbox for donors and staff.
 */
@SpringBootApplication
public class MsNotificationsApplication {

    public static void main(String[] args) {
        SpringApplication.run(MsNotificationsApplication.class, args);
    }
}
