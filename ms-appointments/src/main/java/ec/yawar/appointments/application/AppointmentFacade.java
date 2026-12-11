package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.AppointmentReadRepository;
import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.appointments.domain.SlotId;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * What the donor-facing REST API calls (HU-03): {@link BookingService} for the three writes and the read repository
 * for the views. The caller is always the Keycloak subject; the donor is found through the local eligibility
 * projection, never by asking ms-donors (C-02, C-05). The events of booked and cancelled appointments are published
 * by {@link BookingService} through the outbox, and the eligibility projection is fed by the consumer of
 * {@code donors.eligibility.changed}. Not yet here (next branch): the cancellation of appointments of a closed point
 * (RN-04).
 *
 * <p>The write operations return the view read after the transaction committed, so the response carries the point
 * name and address and the committed version (the ETag). A concurrent change between the commit and that read is
 * harmless: the view is simply the newer state.
 */
@Service
public class AppointmentFacade {

    public static final int MAX_PAGE_SIZE = 50;

    private final BookingService booking;
    private final EligibilityRepository eligibilities;
    private final AppointmentReadRepository reads;

    public AppointmentFacade(BookingService booking, EligibilityRepository eligibilities,
            AppointmentReadRepository reads) {
        this.booking = booking;
        this.eligibilities = eligibilities;
        this.reads = reads;
    }

    /** Errors and Idempotency-Key semantics as {@link BookingService#book}: a repeat returns the same view. */
    public AppointmentView book(String userId, SlotId slotId, String idempotencyKey) {
        return view(booking.book(userId, slotId, idempotencyKey));
    }

    /** Errors as {@link BookingService#reschedule}. */
    public AppointmentView reschedule(String userId, AppointmentId id, SlotId targetSlot, long expectedVersion) {
        return view(booking.reschedule(userId, id, targetSlot, expectedVersion));
    }

    /** As {@link BookingService#cancel}: cancelling twice has the effect of cancelling once. */
    public void cancel(String userId, AppointmentId id) {
        booking.cancel(userId, id);
    }

    /**
     * The caller's appointments, newest first. A caller with no eligibility row yet cannot have appointments, so the
     * answer is an empty page (not an error: a new donor opens "my appointments" before booking anything).
     */
    public AppointmentPage mine(String userId, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("page must be >= 0 and size between 1 and " + MAX_PAGE_SIZE);
        }
        Optional<DonorId> donor = donorOf(userId);
        if (donor.isEmpty()) {
            return new AppointmentPage(List.of(), page, size, false);
        }
        // One extra row tells whether there is a next page, with no count query.
        List<AppointmentView> rows = reads.findByDonor(donor.get(), size + 1, (long) page * size);
        boolean hasNext = rows.size() > size;
        return new AppointmentPage(hasNext ? rows.subList(0, size) : rows, page, size, hasNext);
    }

    /**
     * One appointment of the caller.
     *
     * @throws AppointmentNotFoundException when it does not exist, belongs to another donor or the caller is unknown
     */
    public AppointmentView one(String userId, AppointmentId id) {
        DonorId donor = donorOf(userId).orElseThrow(() -> new AppointmentNotFoundException(id));
        return reads.findByIdAndDonor(id, donor).orElseThrow(() -> new AppointmentNotFoundException(id));
    }

    private Optional<DonorId> donorOf(String userId) {
        return eligibilities.findByUserId(userId).map(Eligibility::donorId);
    }

    private AppointmentView view(Appointment appointment) {
        return reads.findByIdAndDonor(appointment.getId(), appointment.getDonorId())
                .orElseThrow(() -> new AppointmentNotFoundException(appointment.getId()));
    }
}
