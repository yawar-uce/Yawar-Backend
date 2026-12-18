package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.SlotGenerator;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates a point (Sc2) and generates its slots in the same transaction, so it appears in the list with bookable
 * slots at once instead of waiting for the next run of the generation job.
 */
@Service
public class CreatePointUseCase {

    private final DonationPointRepository points;
    private final SlotRepository slots;
    private final SlotGenerator generator;
    private final FreeSlotWindow window;
    private final Clock clock;
    private final int horizonDays;

    public CreatePointUseCase(DonationPointRepository points, SlotRepository slots, SlotGenerator generator,
            FreeSlotWindow window, Clock clock, @Value("${yawar.appointments.slots.horizon-days:14}") int horizonDays) {
        this.points = points;
        this.slots = slots;
        this.generator = generator;
        this.window = window;
        this.clock = clock;
        this.horizonDays = horizonDays;
    }

    @Transactional
    public PointView execute(PointData data) {
        DonationPoint point;
        try {
            if (data.type() == null) {
                throw new IllegalArgumentException("type is required");
            }
            point = DonationPoint.create(data.type(), data.name(), data.address(), data.location(),
                    data.validFrom(), data.validTo(), data.domainSchedules());
        } catch (IllegalArgumentException e) {
            throw new InvalidPointException(e.getMessage());
        }
        data.requireNotExpired(clock);
        DonationPoint saved = points.save(point);
        slots.saveAllIfAbsent(generator.generate(saved, horizonDays));
        return window.view(saved);
    }
}
