package ec.yawar.appointments.interfaces.rest;

import ec.yawar.appointments.application.PointView;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointStatus;
import ec.yawar.appointments.domain.PointType;
import ec.yawar.appointments.domain.Slot;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Schema(name = "PointResponse", description = "A donation point with its schedule and the free slots of the next days",
        requiredProperties = {"id", "type", "name", "address", "lat", "lon", "validFrom", "validTo", "status",
                "schedules", "freeSlots"})
record PointResponse(
        UUID id,
        PointType type,
        String name,
        String address,
        @Schema(description = "Latitude of the point") double lat,
        @Schema(description = "Longitude of the point") double lon,
        @Schema(description = "First day of a TEMPORARY point (local date); null for a FIXED point", nullable = true)
        LocalDate validFrom,
        @Schema(description = "Last day of a TEMPORARY point (local date); null for a FIXED point", nullable = true)
        LocalDate validTo,
        PointStatus status,
        List<ScheduleDto> schedules,
        @Schema(description = "Slots with free places in the next days, by start; always empty for a closed point")
        List<FreeSlot> freeSlots) {

    @Schema(name = "FreeSlot",
            requiredProperties = {"id", "startsAt", "capacity", "free"})
    record FreeSlot(UUID id,
            @Schema(description = "Start of the slot (UTC instant; the point works in America/Guayaquil)") Instant startsAt,
            int capacity,
            @Schema(description = "Places left") int free) {

        static FreeSlot from(Slot s) {
            return new FreeSlot(s.id().value(), s.startsAt(), s.capacity(), s.free());
        }
    }

    static PointResponse from(PointView view) {
        DonationPoint p = view.point();
        return new PointResponse(p.getId().value(), p.getType(), p.getName(), p.getAddress(),
                p.getLocation().lat(), p.getLocation().lon(), p.getValidFrom(), p.getValidTo(), p.getStatus(),
                p.getSchedules().stream().map(ScheduleDto::from).toList(),
                view.freeSlots().stream().map(FreeSlot::from).toList());
    }
}
