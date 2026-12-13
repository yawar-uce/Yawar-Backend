package ec.yawar.appointments.application;

import java.util.List;

/** One page of open points; {@code hasNext} avoids a count query. */
public record PointPage(List<PointView> items, int page, int size, boolean hasNext) {
}
