package ec.yawar.notifications.infrastructure.scheduling;

import ec.yawar.notifications.application.delivery.Sender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Runs the sender in every replica: SKIP LOCKED gives each message to one of them. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SendingSchedule {

    private static final Logger log = LoggerFactory.getLogger(SendingSchedule.class);

    private final Sender sender;

    SendingSchedule(Sender sender) {
        this.sender = sender;
    }

    @Scheduled(initialDelayString = "${yawar.notifications.sending.interval}",
            fixedDelayString = "${yawar.notifications.sending.interval}")
    void run() {
        try {
            sender.run();
        } catch (RuntimeException e) {
            // The next run tries again. Neither the text nor the cause: they could hold an address.
            log.error("Sending the messages failed: {}", e.getClass().getSimpleName());
        }
    }
}
