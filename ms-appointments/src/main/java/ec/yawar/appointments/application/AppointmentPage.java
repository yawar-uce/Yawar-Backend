package ec.yawar.appointments.application;

import java.util.List;

/** One page of a donor's appointments, newest first; {@code hasNext} avoids a count query. */
public record AppointmentPage(List<AppointmentView> items, int page, int size, boolean hasNext) {
}
