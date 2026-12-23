package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.Slot;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lists the points a donor may book (ADR-048): ACTIVE, and a temporary one until the end of its validity, each with
 * its free slots of the next days. Three queries per page whatever its size: the points, the schedules of all of
 * them and the free slots of all of them.
 */
@Service
public class ListPointsUseCase {

    public static final int MAX_PAGE_SIZE = 50;

    private final DonationPointRepository points;
    private final FreeSlotWindow window;
    private final Clock clock;

    public ListPointsUseCase(DonationPointRepository points, FreeSlotWindow window, Clock clock) {
        this.points = points;
        this.window = window;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PointPage execute(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("page must be >= 0 and size between 1 and " + MAX_PAGE_SIZE);
        }
        // One extra row tells whether there is a next page, with no count query.
        List<DonationPoint> rows = points.findOpenForBooking(clock.instant(), size + 1, (long) page * size);
        boolean hasNext = rows.size() > size;
        List<DonationPoint> pageRows = hasNext ? rows.subList(0, size) : rows;
        Map<PointId, List<Slot>> free = window.freeSlotsOf(pageRows);
        return new PointPage(pageRows.stream()
                .map(p -> new PointView(p, free.getOrDefault(p.getId(), List.of()))).toList(), page, size, hasNext);
    }
}
