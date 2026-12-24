package ec.yawar.traceability.interfaces.rest;

import com.fasterxml.jackson.annotation.JsonInclude;
import ec.yawar.traceability.domain.chain.UnitChain;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Everything known about one unit. */
@Schema(name = "UnitChain")
record UnitChainResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) UUID unitId,
        @Schema(types = {"string", "null"}) String component,
        @Schema(types = {"string", "null"}) String bloodType,
        @Schema(requiredMode = RequiredMode.REQUIRED) UnitChain.State state,
        @Schema(types = {"string", "null"}) String stateReason,
        @Schema(types = {"string", "null"}, format = "uuid") UUID bankId,
        @Schema(types = {"string", "null"}, format = "uuid") UUID fridgeId,
        @Schema(types = {"string", "null"}, format = "date-time") Instant collectedAt,
        @Schema(types = {"string", "null"}, format = "date-time") Instant expiresAt,
        @Schema(requiredMode = RequiredMode.REQUIRED) boolean complete,
        @Schema(requiredMode = RequiredMode.REQUIRED) List<UnitChain.MissingLink> missingLinks,
        DonationResponse donation,
        @Schema(requiredMode = RequiredMode.REQUIRED) List<ExcursionResponse> excursions,
        @Schema(requiredMode = RequiredMode.REQUIRED) List<ReservationResponse> reservations,
        DestinationResponse destination,
        @Schema(requiredMode = RequiredMode.REQUIRED) List<TimelineEventResponse> timeline) {

    @Schema(name = "Donation")
    record DonationResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID donationId,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            @Schema(description = "Pseudonymous id of the donor. Absent for logistics", types = {"string", "null"},
                    format = "uuid") Optional<UUID> donorId,
            @Schema(types = {"string", "null"}, format = "uuid") UUID appointmentId,
            @Schema(types = {"string", "null"}, format = "uuid") UUID pointId,
            @Schema(types = {"string", "null"}, format = "date-time") Instant donatedAt) {
    }

    @Schema(name = "Excursion")
    record ExcursionResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID excursionId,
            @Schema(types = {"string", "null"}, format = "uuid") UUID fridgeId,
            @Schema(types = {"string", "null"}) String fridgeLabel,
            @Schema(types = {"string", "null"}, format = "date-time") Instant startedAt,
            @Schema(types = {"string", "null"}, format = "date-time") Instant endedAt,
            @Schema(types = {"boolean", "null"}) Boolean exceededAllowedTime,
            @Schema(types = {"number", "null"}) BigDecimal minTemperature,
            @Schema(types = {"number", "null"}) BigDecimal maxTemperature,
            @Schema(description = "It blocked or discarded the unit", requiredMode = RequiredMode.REQUIRED)
            boolean affectedUnit,
            @Schema(types = {"boolean", "null"}) Boolean demo) {
    }

    @Schema(name = "UnitReservation")
    record ReservationResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID reservationId,
            @Schema(types = {"string", "null"}, format = "uuid") UUID requestId,
            @Schema(types = {"string", "null"}) String hospitalCode,
            @Schema(requiredMode = RequiredMode.REQUIRED) UnitChain.ReservationStatus status,
            @Schema(types = {"string", "null"}, format = "date-time") Instant reservedAt,
            @Schema(types = {"string", "null"}, format = "date-time") Instant dispatchedAt,
            @Schema(types = {"string", "null"}, format = "date-time") Instant deliveredAt,
            @Schema(types = {"string", "null"}, format = "date-time") Instant releasedAt,
            @Schema(types = {"string", "null"}) String releaseReason) {
    }

    @Schema(name = "Destination")
    record DestinationResponse(
            @Schema(types = {"string", "null"}) String hospitalCode,
            @Schema(types = {"string", "null"}, format = "uuid") UUID requestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID reservationId,
            @Schema(types = {"string", "null"}, format = "date-time") Instant dispatchedAt,
            @Schema(types = {"string", "null"}, format = "date-time") Instant deliveredAt) {
    }

    @Schema(name = "TimelineEvent")
    record TimelineEventResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) long position,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID eventId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String eventType,
            @Schema(requiredMode = RequiredMode.REQUIRED) String producer,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant occurredAt) {
    }

    static UnitChainResponse from(UnitChain c, Reader reader) {
        UnitChain.Donation d = c.donation();
        UnitChain.Destination to = c.destination();
        return new UnitChainResponse(c.unitId(), c.component(), c.bloodType(), c.state(), c.stateReason(), c.bankId(),
                c.fridgeId(), c.collectedAt(), c.expiresAt(), c.complete(), c.missingLinks().stream().sorted().toList(),
                d == null ? null : new DonationResponse(d.donationId(), reader.donor(d.donorId()), d.appointmentId(),
                        d.pointId(), d.donatedAt()),
                c.excursions().stream().map(e -> new ExcursionResponse(e.excursionId(), e.fridgeId(), e.fridgeLabel(),
                        e.startedAt(), e.endedAt(), e.exceededAllowedTime(), e.minTemperature(), e.maxTemperature(),
                        e.affectedUnit(), e.demo())).toList(),
                c.reservations().stream().map(r -> new ReservationResponse(r.reservationId(), r.requestId(),
                        r.hospitalCode(), r.status(), r.reservedAt(), r.dispatchedAt(), r.deliveredAt(), r.releasedAt(),
                        r.releaseReason())).toList(),
                to == null ? null : new DestinationResponse(to.hospitalCode(), to.requestId(), to.reservationId(),
                        to.dispatchedAt(), to.deliveredAt()),
                c.timeline().stream().map(e -> new TimelineEventResponse(e.position(), e.eventId(), e.eventType(),
                        e.producer(), e.occurredAt())).toList());
    }
}
