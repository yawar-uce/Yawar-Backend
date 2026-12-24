package ec.yawar.notifications.application.appointment;

import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.domain.appointment.Appointment;
import ec.yawar.notifications.domain.message.Texts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes the reminders that are due. Any replica can run it: the lock of the donor and a second look decide who writes it.
 * After an outage they go out late, and never once the appointment began.
 */
@Service
public class Reminders {

    private static final int BATCH = 200;
    private static final Duration KEPT = Duration.ofDays(7);

    private final AppointmentStore store;
    private final RecipientStore recipients;
    private final Messages messages;
    private final TransactionTemplate tx;
    private final Clock clock;

    Reminders(AppointmentStore store, RecipientStore recipients, Messages messages, TransactionTemplate tx,
            Clock clock) {
        this.store = store;
        this.recipients = recipients;
        this.messages = messages;
        this.tx = tx;
        this.clock = clock;
    }

    /** The same for the same place and time, so it is written once. */
    static String source(Appointment appointment) {
        return "reminder:" + appointment.id() + ":" + appointment.version();
    }

    public void run() {
        List<Appointment> due;
        do {
            due = tx.execute(t -> store.due(clock.instant(), BATCH));
            due.forEach(a -> tx.executeWithoutResult(t -> remind(a)));
        } while (due.size() == BATCH);
        tx.executeWithoutResult(t -> store.forget(clock.instant().minus(KEPT)));
    }

    private void remind(Appointment seen) {
        recipients.lock(seen.donorId());
        Appointment appointment = store.find(seen.id(), seen.donorId());
        Instant now = clock.instant();
        if (appointment.remindAt() == null || appointment.remindAt().isAfter(now)) {
            return;
        }
        store.save(appointment.reminded());
        Instant begins = appointment.visit().begins();
        if (begins.isAfter(now)) {
            messages.toDonor(source(appointment), appointment.donorId(), Texts.reminder(appointment.visit()), begins);
        }
    }
}
