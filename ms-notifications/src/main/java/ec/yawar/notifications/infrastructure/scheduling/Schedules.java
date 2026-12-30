package ec.yawar.notifications.infrastructure.scheduling;

import ec.yawar.notifications.application.appointment.Reminders;
import ec.yawar.notifications.application.contact.InvitationStop;
import ec.yawar.notifications.application.delivery.Sender;
import ec.yawar.notifications.application.request.RetainedContacts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Runs the jobs in every replica: each one finds out in the database what no other is doing. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class Schedules {

    private static final Logger log = LoggerFactory.getLogger(Schedules.class);

    private final Sender sender;
    private final Reminders reminders;
    private final RetainedContacts retained;
    private final InvitationStop stop;

    Schedules(Sender sender, Reminders reminders, RetainedContacts retained, InvitationStop stop) {
        this.sender = sender;
        this.reminders = reminders;
        this.retained = retained;
        this.stop = stop;
    }

    @Scheduled(initialDelayString = "${yawar.notifications.sending.interval}",
            fixedDelayString = "${yawar.notifications.sending.interval}")
    void send() {
        attempt("sender", sender::run);
    }

    @Scheduled(initialDelayString = "${yawar.notifications.reminders.interval}",
            fixedDelayString = "${yawar.notifications.reminders.interval}")
    void remind() {
        attempt("reminders", reminders::run);
    }

    @Scheduled(initialDelayString = "${yawar.notifications.lookback.purge-interval}",
            fixedDelayString = "${yawar.notifications.lookback.purge-interval}")
    void purge() {
        attempt("retention", retained::purge);
    }

    @Scheduled(initialDelayString = "${yawar.notifications.invitations.purge-interval}",
            fixedDelayString = "${yawar.notifications.invitations.purge-interval}")
    void forgetStopCodes() {
        attempt("stop codes", stop::purge);
    }

    private static void attempt(String job, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            // The next run tries again. Neither the text nor the cause: they could hold an address.
            log.error("The job {} failed: {}", job, e.getClass().getSimpleName());
        }
    }
}
