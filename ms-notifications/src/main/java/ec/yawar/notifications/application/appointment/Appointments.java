package ec.yawar.notifications.application.appointment;

import ec.yawar.notifications.application.delivery.Deliveries;
import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.domain.appointment.Appointment;
import ec.yawar.notifications.domain.message.Message;
import ec.yawar.notifications.domain.message.Texts;
import ec.yawar.notifications.domain.message.Visit;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Follows the appointments: tells the donor what changed and keeps when to remind them. */
@Service
public class Appointments {

    private final AppointmentStore store;
    private final RecipientStore recipients;
    private final Messages messages;
    private final Deliveries deliveries;
    private final Duration lead;

    Appointments(AppointmentStore store, RecipientStore recipients, Messages messages, Deliveries deliveries,
            @Value("${yawar.notifications.reminders.lead}") Duration lead) {
        this.store = store;
        this.recipients = recipients;
        this.messages = messages;
        this.deliveries = deliveries;
        this.lead = lead;
    }

    @Transactional
    public void booked(String source, UUID id, UUID donorId, long version, Instant bookedAt, Visit visit) {
        if (change(id, donorId, a -> a.booked(version, visit, bookedAt, lead))) {
            Message message = version > 0 ? Texts.rescheduled(visit) : Texts.booked(visit);
            messages.toDonor(source, donorId, message, visit.begins());
        }
    }

    @Transactional
    public void cancelledByDonor(UUID id, UUID donorId, long version) {
        change(id, donorId, a -> a.cancelled(version));
    }

    @Transactional
    public void pointClosed(String source, UUID id, UUID donorId, long version, LocalDate date) {
        if (change(id, donorId, a -> a.cancelled(version))) {
            messages.toDonor(source, donorId, Texts.pointClosed(date));
        }
    }

    @Transactional
    public void donated(String source, UUID id, UUID donorId, LocalDate date) {
        change(id, donorId, Appointment::donated);
        messages.toDonor(source, donorId, Texts.donationThanks(date));
    }

    /** @return false when the event was late, or the account was deleted */
    private boolean change(UUID id, UUID donorId, UnaryOperator<Appointment> event) {
        if (recipients.lock(donorId).erased()) {
            return false;
        }
        Appointment before = store.find(id, donorId);
        Appointment after = event.apply(before);
        if (after.equals(before)) {
            return false;
        }
        store.save(after);
        // One that is still waiting to go out speaks of the place before.
        deliveries.cancelBySource(donorId, Reminders.source(before));
        return true;
    }
}
