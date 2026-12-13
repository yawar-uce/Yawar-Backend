package ec.yawar.appointments.interfaces.rest;

import ec.yawar.appointments.application.AppointmentPage;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(name = "AppointmentPageResponse", description = "One page of the caller's appointments, newest first",
        requiredProperties = {"items", "page", "size", "hasNext"})
record AppointmentPageResponse(List<AppointmentResponse> items, int page, int size,
        @Schema(description = "True when a next page exists") boolean hasNext) {

    static AppointmentPageResponse from(AppointmentPage page) {
        return new AppointmentPageResponse(page.items().stream().map(AppointmentResponse::from).toList(),
                page.page(), page.size(), page.hasNext());
    }
}
