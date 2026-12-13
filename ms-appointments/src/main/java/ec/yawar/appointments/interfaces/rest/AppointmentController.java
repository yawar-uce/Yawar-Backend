package ec.yawar.appointments.interfaces.rest;

import ec.yawar.appointments.application.AppointmentFacade;
import ec.yawar.appointments.application.AppointmentView;
import com.fasterxml.jackson.annotation.JsonInclude;
import ec.yawar.appointments.application.ListIntakeAppointmentsUseCase;
import ec.yawar.appointments.application.RecordDonationUseCase;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.Donation;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.SlotId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The donor's own appointments (HU-03, YAW-239). SecurityConfig lets only the role donor in; the caller is the JWT
 * subject, mapped to a donor by the use case, so every operation is limited to the caller's own appointments (T01):
 * another donor's id answers 404, exactly like an id that does not exist. The one staff operation is recording the
 * donation at intake (role recruitment only, YAW-240), which works on any appointment by id.
 */
@RestController
@RequestMapping("/api/v1/appointments")
@Tag(name = "Appointments")
class AppointmentController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    /** 8 to 64 characters of letters, digits and {@code . _ : -} (a UUID fits); the column allows 128. */
    private static final Pattern KEY_FORMAT = Pattern.compile("[A-Za-z0-9._:-]{8,64}");
    /** A strong ETag of this API: the version number in quotes. */
    private static final Pattern STRONG_VERSION = Pattern.compile("\"(\\d{1,18})\"");
    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    private static final String BASE = "/api/v1/appointments/";

    private final AppointmentFacade appointments;
    private final RecordDonationUseCase intake;
    private final ListIntakeAppointmentsUseCase intakeList;

    AppointmentController(AppointmentFacade appointments, RecordDonationUseCase intake,
            ListIntakeAppointmentsUseCase intakeList) {
        this.appointments = appointments;
        this.intake = intake;
        this.intakeList = intakeList;
    }

    /** The recorded donation: identifiers and the instant only. No clinical data, no staff identity. */
    @Schema(name = "DonationResponse", description = "A donation recorded at intake",
            requiredProperties = {"donationId", "appointmentId", "donorId", "pointId", "donatedAt"})
    record DonationResponse(UUID donationId, UUID appointmentId, UUID donorId, UUID pointId,
            @Schema(description = "When it was recorded (UTC instant, the database clock)") Instant donatedAt) {

        static DonationResponse from(Donation d) {
            return new DonationResponse(d.id(), d.appointmentId().value(), d.donorId().value(), d.pointId().value(),
                    d.donatedAt());
        }
    }

    @PostMapping
    @Operation(operationId = "bookAppointment", summary = "Book a place in a slot (role donor)",
            description = "Takes one place of the slot for the caller (RN-01, RN-02). `Idempotency-Key` is required: a "
                    + "repeat with the same key and the same slot returns the stored appointment (201 again, same body "
                    + "and `Location`) and takes nothing more; the same key with another slot answers 422 "
                    + "`idempotency-key-reused`. A donor has one active appointment and at most one per local day. "
                    + "A caller whose profile has not reached this service yet gets 409 `donor-not-ready` with "
                    + "`Retry-After: 5`.")
    @ApiResponse(responseCode = "201", description = "Booked (or the stored result of a repeated request)",
            headers = {@Header(name = HttpHeaders.LOCATION, description = "URL of the appointment", schema = @Schema(type = "string")),
                    @Header(name = HttpHeaders.ETAG, description = "Appointment version", schema = @Schema(type = "string"))},
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = AppointmentResponse.class)))
    @ApiResponse(responseCode = "400", description = "`idempotency-key-required` (header missing or blank), "
            + "`idempotency-key-invalid` (not 8 to 64 characters of letters, digits and `. _ : -`) or `invalid-request` "
            + "(the body is missing a valid `slotId`)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the donor role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`slot-not-found`: no such slot",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "`slot-full` (no place left, or the slot is withdrawn), "
            + "`already-booked` (the donor already has an active appointment or one that day) or `donor-not-ready` "
            + "(no profile data yet; `Retry-After: 5`)",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Seconds to wait before repeating the request", schema = @Schema(type = "integer", format = "int32")),
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`not-eligible` (`nextEligibleDate` is the first day the donor can "
            + "book for, when known), `point-closed`, `slot-in-the-past` or `idempotency-key-reused`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "503", description = "`busy-try-again`: a lock was not available in time, or deadlocks "
            + "kept repeating; nothing "
            + "changed, repeat the same request after `Retry-After` seconds",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Seconds to wait before repeating the request", schema = @Schema(type = "integer", format = "int32")),
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<AppointmentResponse> book(Authentication authentication,
            @Parameter(description = "Client-chosen key (8 to 64 characters of letters, digits and `. _ : -`; a UUID "
                    + "is fine), the same for every retry of one booking", required = true,
                    schema = @Schema(type = "string", minLength = 8, maxLength = 64,
                            pattern = "^[A-Za-z0-9._:-]{8,64}$"))
            @RequestHeader(value = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody AppointmentRequest request) {
        requireValidKey(idempotencyKey);
        AppointmentView view = appointments.book(authentication.getName(), new SlotId(request.slotId()),
                idempotencyKey);
        return ResponseEntity.created(URI.create(BASE + view.id().value())).eTag(AppointmentResponse.etag(view))
                .body(AppointmentResponse.from(view));
    }

    @PutMapping("/{id}")
    @Operation(operationId = "rescheduleAppointment", summary = "Move the appointment to another slot (role donor)",
            description = "In one transaction the old place is freed and the new one taken, or nothing changes; the "
                    + "eligibility is checked again for the new date. Send the ETag of the last read in `If-Match` "
                    + "(only the strong form `\"<version>\"` matches). Moving to the slot it already has changes nothing. "
                    + "A slot that has started can be neither left nor chosen.")
    @ApiResponse(responseCode = "200", description = "The appointment in its new slot",
            headers = @Header(name = HttpHeaders.ETAG, description = "New version", schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = AppointmentResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID or the body has no valid `slotId`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the donor role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`appointment-not-found` (also another donor's appointment, or a "
            + "caller whose profile has not reached this service) or `slot-not-found`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "`slot-full` (also a withdrawn slot), `already-booked` or "
            + "`appointment-not-bookable-state` (the appointment is not BOOKED)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "412", description = "`stale-appointment`: `If-Match` is not the current version, or not "
            + "a strong ETag of this API; read the appointment again",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`not-eligible` (with `nextEligibleDate` when known), "
            + "`point-closed` or `slot-in-the-past`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "428", description = "`if-match-required`: `If-Match` is missing",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "503", description = "`busy-try-again`: nothing changed, repeat after `Retry-After` seconds",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Seconds to wait before repeating the request", schema = @Schema(type = "integer", format = "int32")),
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<AppointmentResponse> reschedule(Authentication authentication, @PathVariable UUID id,
            @Parameter(description = "ETag of the appointment being moved", required = true)
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody AppointmentRequest request) {
        if (ifMatch == null || ifMatch.isBlank()) {
            ProblemDetail problem = ProblemExceptionHandler.problem(HttpStatus.PRECONDITION_REQUIRED,
                    "if-match-required", "Falta If-Match", "Envía en If-Match la versión que estás editando.");
            throw new ErrorResponseException(HttpStatus.PRECONDITION_REQUIRED, problem, null);
        }
        AppointmentView view = appointments.reschedule(authentication.getName(), new AppointmentId(id),
                new SlotId(request.slotId()), expectedVersion(ifMatch));
        return ResponseEntity.ok().eTag(AppointmentResponse.etag(view)).body(AppointmentResponse.from(view));
    }

    @DeleteMapping("/{id}")
    @Operation(operationId = "cancelAppointment", summary = "Cancel the appointment (role donor)",
            description = "Frees the place. Idempotent: cancelling an appointment that is already cancelled answers 204 "
                    + "again. An appointment whose slot has started cannot be cancelled (it is a no-show or a donation).")
    @ApiResponse(responseCode = "204", description = "Cancelled (or it was already)", content = @Content)
    @ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the donor role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`appointment-not-found` (also another donor's appointment, or a "
            + "caller whose profile has not reached this service)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "`appointment-not-bookable-state`: already COMPLETED or NO_SHOW",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`slot-in-the-past`: the slot has started",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "503", description = "`busy-try-again`: nothing changed, repeat after `Retry-After` seconds",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Seconds to wait before repeating the request", schema = @Schema(type = "integer", format = "int32")),
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<Void> cancel(Authentication authentication, @PathVariable UUID id) {
        appointments.cancel(authentication.getName(), new AppointmentId(id));
        return ResponseEntity.noContent().build();
    }

    /** One line of the intake list: ids, start, status and two flags. No name and no contact data of the donor. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "IntakeAppointmentResponse", description = "An appointment on the intake list of a point and day",
            requiredProperties = {"appointmentId", "donorId", "startsAt", "status", "profileComplete", "eligibleToday"})
    record IntakeAppointmentResponse(UUID appointmentId, UUID donorId,
            @Schema(description = "Start of the slot (UTC instant), kept on the appointment itself") Instant startsAt,
            @Schema(allowableValues = {"BOOKED", "COMPLETED", "NO_SHOW"},
                    description = "CANCELLED appointments are never listed") AppointmentStatus status,
            @Schema(description = "False also when the donor's profile has not reached this service yet") boolean profileComplete,
            @Schema(description = "Whether the donor may donate today: the eligibility projection says so and this "
                    + "service holds no donation of the donor within the minimum interval, the same rules as "
                    + "recording the donation") boolean eligibleToday,
            @Schema(description = "The donation, once recorded (status COMPLETED); the field is left out until then")
            UUID donationId) {

        static IntakeAppointmentResponse from(ListIntakeAppointmentsUseCase.Item i) {
            return new IntakeAppointmentResponse(i.appointmentId().value(), i.donorId().value(), i.startsAt(),
                    i.status(), i.profileComplete(), i.eligibleToday(), i.donationId());
        }
    }

    @Schema(name = "IntakePageResponse", description = "One page of the intake list, by start time",
            requiredProperties = {"items", "page", "size", "hasNext"})
    record IntakePageResponse(List<IntakeAppointmentResponse> items, int page, int size,
            @Schema(description = "True when a next page exists") boolean hasNext) {
    }

    @GetMapping
    @Operation(operationId = "listIntakeAppointments", summary = "The appointments of a point and day (role recruitment)",
            description = "Every appointment of the point on that local date (America/Guayaquil) except the CANCELLED "
                    + "ones, by start time, at most 50 per page. The date must be today by the database clock, the "
                    + "day before or the day after, else 400. Each line has: ids, start, status, whether the donor profile is "
                    + "complete, whether the donor may donate today and the donation once recorded. It carries no names "
                    + "and no contact data.")
    @ApiResponse(responseCode = "200", description = "One page of appointments",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = IntakePageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: `pointId` or `date` missing or malformed, `date` "
            + "more than one day from today (database clock; field `date`), or page or size out of range",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the recruitment role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`point-not-found`: no such point",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    IntakePageResponse listForIntake(
            @Parameter(description = "The donation point", required = true) @RequestParam(required = false) UUID pointId,
            @Parameter(description = "Local date, ISO yyyy-MM-dd: today (database clock) or one day either side", required = true) @RequestParam(required = false) LocalDate date,
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @Parameter(description = "Appointments per page, 1 to 50") @RequestParam(defaultValue = "20") @Min(1) @Max(AppointmentFacade.MAX_PAGE_SIZE) int size) {
        if (pointId == null || date == null) {
            ProblemDetail problem = ProblemExceptionHandler.invalidRequest();
            problem.setProperty("fields", java.util.stream.Stream.of(pointId == null ? "pointId" : null,
                    date == null ? "date" : null).filter(java.util.Objects::nonNull).toList());
            throw new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, null);
        }
        ListIntakeAppointmentsUseCase.Page result = intakeList.list(new PointId(pointId), date, page, size);
        return new IntakePageResponse(result.items().stream().map(IntakeAppointmentResponse::from).toList(),
                result.page(), result.size(), result.hasNext());
    }

    @PostMapping("/{id}/donation")
    @Operation(operationId = "recordDonation", summary = "Record the donation at intake (role recruitment)",
            description = "The donor came: the appointment, which must be BOOKED and dated today by the database clock "
                    + "(America/Guayaquil), becomes COMPLETED, the donation is stored and `appointments.donation.recorded` "
                    + "is published (identifiers only, no clinical data). The donor profile must be complete and the "
                    + "donor eligible today. `Idempotency-Key` is required: a repeat with the same key by the same staff "
                    + "member returns the stored donation (201 again) and publishes nothing more; the same key repeated "
                    + "by another staff member answers 409 `donation-already-recorded`; the same key for another "
                    + "appointment answers 422 `idempotency-key-reused`. The ETag is the version of the appointment after the change.")
    @ApiResponse(responseCode = "201", description = "Recorded (or the stored result of a repeated request)",
            headers = @Header(name = HttpHeaders.ETAG, description = "Appointment version", schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = DonationResponse.class)))
    @ApiResponse(responseCode = "400", description = "`idempotency-key-required` (header missing or blank), "
            + "`idempotency-key-invalid` (not 8 to 64 characters of letters, digits and `. _ : -`) or `invalid-request` "
            + "(the id is not a UUID)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the recruitment role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`appointment-not-found`: no such appointment",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "`appointment-not-bookable-state` (CANCELLED or NO_SHOW), "
            + "`donation-already-recorded` (COMPLETED, by another request or by the same key of another staff member) or `donor-not-ready` (the donor profile has "
            + "not reached this service; `Retry-After: 5`)",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Seconds to wait before repeating the request", schema = @Schema(type = "integer", format = "int32")),
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "`appointment-not-today` (the appointment is dated another local "
            + "day), `profile-incomplete` (mandatory donor data missing, HU-03 scenario 3), `not-eligible` "
            + "(`nextEligibleDate` when known; also a donation recorded here within the minimum interval) or "
            + "`idempotency-key-reused`",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "503", description = "`busy-try-again`: a lock was not available in time, or deadlocks "
            + "kept repeating; nothing changed, repeat the same request after `Retry-After` seconds",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Seconds to wait before repeating the request", schema = @Schema(type = "integer", format = "int32")),
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<DonationResponse> recordDonation(Authentication authentication, @PathVariable UUID id,
            @Parameter(description = "Client-chosen key (8 to 64 characters of letters, digits and `. _ : -`; a UUID "
                    + "is fine), the same for every retry of one recording", required = true,
                    schema = @Schema(type = "string", minLength = 8, maxLength = 64,
                            pattern = "^[A-Za-z0-9._:-]{8,64}$"))
            @RequestHeader(value = IDEMPOTENCY_KEY, required = false) String idempotencyKey) {
        requireValidKey(idempotencyKey);
        RecordDonationUseCase.Recorded recorded = intake.record(authentication.getName(), new AppointmentId(id),
                idempotencyKey);
        return ResponseEntity.status(HttpStatus.CREATED).eTag("\"" + recorded.appointmentVersion() + "\"")
                .body(DonationResponse.from(recorded.donation()));
    }

    @GetMapping("/me")
    @Operation(operationId = "listMyAppointments", summary = "The caller's appointments (role donor)",
            description = "Newest slot first, at most 50 per page, each with the name and address of its point and the "
                    + "start of its slot. `etag` of each item is the value to send in `If-Match` when moving it. A "
                    + "caller whose profile has not reached this service yet gets an empty page.")
    @ApiResponse(responseCode = "200", description = "One page of appointments",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = AppointmentPageResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: page or size out of range",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the donor role; empty body",
            content = @Content)
    AppointmentPageResponse mine(Authentication authentication,
            @Parameter(description = "Page number, from 0") @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @Parameter(description = "Appointments per page, 1 to 50") @RequestParam(defaultValue = "20") @Min(1) @Max(AppointmentFacade.MAX_PAGE_SIZE) int size) {
        return AppointmentPageResponse.from(appointments.mine(authentication.getName(), page, size));
    }

    @GetMapping("/{id}")
    @Operation(operationId = "getAppointment", summary = "One of the caller's appointments (role donor)",
            description = "Only the owner sees it: another donor's appointment answers 404, like a missing one. The ETag "
                    + "is the version to send in `If-Match` when moving it.")
    @ApiResponse(responseCode = "200", description = "The appointment",
            headers = @Header(name = HttpHeaders.ETAG, description = "Appointment version", schema = @Schema(type = "string")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = AppointmentResponse.class)))
    @ApiResponse(responseCode = "400", description = "`invalid-request`: the id is not a UUID",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Missing or invalid token; empty body, WWW-Authenticate header",
            content = @Content)
    @ApiResponse(responseCode = "403", description = "The token does not have the donor role; empty body",
            content = @Content)
    @ApiResponse(responseCode = "404", description = "`appointment-not-found`: no such appointment of the caller",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    ResponseEntity<AppointmentResponse> one(Authentication authentication, @PathVariable UUID id) {
        AppointmentView view = appointments.one(authentication.getName(), new AppointmentId(id));
        return ResponseEntity.ok().eTag(AppointmentResponse.etag(view)).body(AppointmentResponse.from(view));
    }

    /** Missing or blank: 400 idempotency-key-required; wrong length or characters: 400 idempotency-key-invalid. */
    static void requireValidKey(String key) {
        if (key == null || key.isBlank()) {
            throw badRequest("idempotency-key-required", "Falta Idempotency-Key",
                    "Envía en Idempotency-Key un valor único por reserva (por ejemplo un UUID).");
        }
        if (!KEY_FORMAT.matcher(key).matches()) {
            throw badRequest("idempotency-key-invalid", "Idempotency-Key no válido",
                    "Idempotency-Key debe tener de 8 a 64 caracteres: letras, dígitos y . _ : -");
        }
    }

    /**
     * The version in a strong ETag ({@code "3"}). Anything else (weak, list, {@code *}, garbage) gives -1, which no
     * stored version equals, so the service answers 412: nothing is guessed from a value it cannot compare.
     */
    static long expectedVersion(String ifMatch) {
        var matcher = STRONG_VERSION.matcher(ifMatch.trim());
        return matcher.matches() ? Long.parseLong(matcher.group(1)) : -1;
    }

    private static ErrorResponseException badRequest(String type, String title, String detail) {
        return new ErrorResponseException(HttpStatus.BAD_REQUEST,
                ProblemExceptionHandler.problem(HttpStatus.BAD_REQUEST, type, title, detail), null);
    }
}
