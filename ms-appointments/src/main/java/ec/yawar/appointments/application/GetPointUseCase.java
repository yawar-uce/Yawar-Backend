package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.domain.PointId;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * One point with its free slots. Staff (recruitment, administrator) see any point; everybody else only a point that
 * is open for booking, and a closed or expired one is reported as not found (T01).
 */
@Service
public class GetPointUseCase {

    private final DonationPointRepository points;
    private final FreeSlotWindow window;
    private final Clock clock;

    public GetPointUseCase(DonationPointRepository points, FreeSlotWindow window, Clock clock) {
        this.points = points;
        this.window = window;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PointView execute(PointId id, boolean staff) {
        return points.findById(id)
                .filter(p -> staff || p.isOpenForBooking(clock.instant()))
                .map(window::view)
                .orElseThrow(() -> new PointNotFoundException(id));
    }
}
