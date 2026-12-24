package ec.yawar.notifications.application.appointment;

import ec.yawar.notifications.application.recipient.DonorData;
import ec.yawar.notifications.domain.appointment.Appointment;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Port to the appointments that may need a reminder. The lock of the donor protects them. */
public interface AppointmentStore extends DonorData {

    /** {@link Appointment#unknown} when nothing is stored. */
    Appointment find(UUID id, UUID donorId);

    /** Those of the donor that did not begin yet, the next one first. */
    List<Appointment> upcoming(UUID donorId, Instant now);

    void save(Appointment appointment);

    /** Those whose reminder is due, without a lock: look again after locking the donor. */
    List<Appointment> due(Instant now, int limit);

    /** Forgets the visits that began, and the ends that were written, before that moment. */
    void forget(Instant before);
}
