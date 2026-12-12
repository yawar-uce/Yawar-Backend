package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.AppointmentReadRepository;
import ec.yawar.appointments.application.port.out.AppointmentReadRepository.IntakeRow;
import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.EligibilitySpecification;
import ec.yawar.appointments.domain.PointId;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The staff list of one point and local date for the intake desk (YAW-240): every appointment except the CANCELLED
 * ones, by start time, with what staff need to decide at the desk and nothing personal: ids, the start, the status,
 * whether the profile is complete, whether the donor may donate today and the donation once recorded. No name and no
 * contact data (ms-donors owns them and this service never holds them).
 *
 * <p>The start time comes from the appointment row itself, not from its slot, so it never depends on the slot row
 * (an edit or close keeps the slots that appointments reference, but {@code appointment.slot_id} stays nullable).
 * "Today" and the eligibility rule use the database clock, like intake does, and the date asked for must be today or
 * one day either side of it. {@code eligibleToday} is false when the donor's eligibility says so or when this
 * service's own donation table holds a donation of the donor within the intake minimum interval, as recording would
 * refuse it. A donor without an eligibility row yet
 * is listed with {@code profileComplete} and {@code eligibleToday} false. The point must exist (404); any recruitment
 * staff member may list any point.
 */
@Service
public class ListIntakeAppointmentsUseCase {

    /** One line of the list. */
    public record Item(AppointmentId appointmentId, DonorId donorId, Instant startsAt, AppointmentStatus status,
            boolean profileComplete, boolean eligibleToday, UUID donationId) {
    }

    /** One page; {@code hasNext} avoids a count query. */
    public record Page(List<Item> items, int page, int size, boolean hasNext) {
    }

    private final AppointmentReadRepository reads;
    private final DonationPointRepository points;
    private final Period minInterval;
    private final EligibilitySpecification eligibilityRule = new EligibilitySpecification();

    public ListIntakeAppointmentsUseCase(AppointmentReadRepository reads, DonationPointRepository points,
            @Value("${yawar.appointments.intake.min-interval:P3M}") Period minInterval) {
        this.reads = reads;
        this.points = points;
        this.minInterval = minInterval;
    }

    /**
     * @throws IntakeDateOutOfRangeException when {@code date} is more than one day from today (database clock)
     * @throws PointNotFoundException when the point does not exist
     * @throws IllegalArgumentException when {@code page} is negative or {@code size} is not between 1 and 50
     */
    public Page list(PointId pointId, LocalDate date, int page, int size) {
        if (page < 0 || size < 1 || size > AppointmentFacade.MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("page must be >= 0 and size between 1 and "
                    + AppointmentFacade.MAX_PAGE_SIZE);
        }
        // The desk needs yesterday (late arrivals), today and tomorrow, nothing else: the list is bounded by the
        // database clock, the one that decides "today" at intake.
        LocalDate today = reads.databaseToday();
        if (date.isBefore(today.minusDays(1)) || date.isAfter(today.plusDays(1))) {
            throw new IntakeDateOutOfRangeException();
        }
        points.findById(pointId).orElseThrow(() -> new PointNotFoundException(pointId));
        List<IntakeRow> rows = reads.findIntakeRows(pointId, date, size + 1, (long) page * size);
        boolean hasNext = rows.size() > size;
        List<Item> items = (hasNext ? rows.subList(0, size) : rows).stream().map(this::item).toList();
        return new Page(items, page, size, hasNext);
    }

    private Item item(IntakeRow row) {
        boolean complete = row.eligibility() != null && row.eligibility().profileComplete();
        // The same two rules as recording the donation: the projection, and this service's own record of the last
        // donation within the minimum interval (a stale projection must not show "eligible").
        boolean withinInterval = row.lastDonationDate() != null
                && row.today().isBefore(row.lastDonationDate().plus(minInterval));
        boolean eligible = row.eligibility() != null && !withinInterval
                && eligibilityRule.isSatisfiedBy(row.eligibility(), row.today(), row.today());
        return new Item(row.id(), row.donorId(), row.startsAt(), row.status(), complete, eligible, row.donationId());
    }
}
