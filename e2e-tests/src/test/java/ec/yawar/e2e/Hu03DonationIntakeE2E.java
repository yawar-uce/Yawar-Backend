package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ec.yawar.e2e.AppointmentsApi.Slot;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * HU-03 (donation at intake, YAW-240) with the eligibility of HU-04/RF-11 (YAW-43), end to end over RabbitMQ:
 * ms-donors publishes {@code donors.eligibility.changed}, ms-appointments projects it, staff record the donation,
 * ms-appointments publishes {@code appointments.donation.recorded} and ms-donors stores the last donation.
 *
 * <p><b>A slot for today.</b> Slots exist only for the next days of a point's weekly schedule, cut when the point is
 * created or edited, and a slot that has started cannot be booked. So the point of this class has, for today's
 * weekday, a window from 00:00 to 23:55 in 5-minute slots, and the test books the first slot at least
 * {@value #MIN_AHEAD_MINUTES} minutes ahead. The API cannot give a bookable slot for today in the last minutes
 * of the local day (no slot starts after 23:50, and the booking itself needs a few minutes of margin), so the class
 * is <b>skipped</b> (an assumption) when less than {@link #TIME_BUDGET} of the local day in America/Guayaquil is left;
 * it never writes to the database to get around that. Intake is allowed from the moment of booking: it needs the
 * appointment to be dated today, not the slot to have started.
 *
 * <p>The assumption is evaluated in every test that books a slot of today (not once per class), because a class that
 * starts at 23:30 can have a test that starts after the budget is gone.
 */
@ExtendWith(E2eEnvironment.class)
class Hu03DonationIntakeE2E {

    private static final int MIN_AHEAD_MINUTES = 4;
    private static final Duration POLL = Duration.ofSeconds(3);   // Retry-After is 5 s; the per-user limit is 60/min
    private static final Duration AWAIT_MAX = Duration.ofSeconds(90);
    /**
     * What a test that books today needs before local midnight: the slot is at least MIN_AHEAD_MINUTES ahead, the
     * booking and the recording can each wait AWAIT_MAX for the projection, plus two minutes of margin. With the
     * values above that is 9 minutes (the last slot of today starts at 23:55).
     */
    private static final Duration TIME_BUDGET =
            Duration.ofMinutes(MIN_AHEAD_MINUTES).plus(AWAIT_MAX.multipliedBy(2)).plusMinutes(2);
    private static final int OPEN_CAPACITY = 100;

    private static AppointmentsApi api;
    private static String pointId;

    @BeforeAll
    static void createPoint(E2eEnvironment.Stack stack) {
        api = new AppointmentsApi(stack);
        String staff = stack.recruitment().token();
        api.awaitReachable(staff);
        DayOfWeek today = ZonedDateTime.now(AppointmentsApi.ECUADOR).getDayOfWeek();
        List<Map<String, Object>> schedules = new ArrayList<>();
        for (DayOfWeek day : DayOfWeek.values()) {
            schedules.add(day == today
                    ? AppointmentsApi.schedule(day, "00:00", "23:55", 5, 5)
                    : AppointmentsApi.schedule(day, "08:00", "09:00", 60, OPEN_CAPACITY));
        }
        pointId = api.createPoint(staff, schedules);
    }

    @AfterAll
    static void closePoint(E2eEnvironment.Stack stack) {
        if (api != null) {
            api.closeAll(stack.recruitment().token());
        }
    }

    /** Skips the test (never fails it) when the local day is too close to its end for a slot of today. */
    private static void assumeTimeLeftToday() {
        ZonedDateTime now = ZonedDateTime.now(AppointmentsApi.ECUADOR);
        Duration left = Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(AppointmentsApi.ECUADOR));
        assumeTrue(left.compareTo(TIME_BUDGET) >= 0, "It is " + now.toLocalTime().withNano(0) + " in Ecuador: only "
                + left.toMinutes() + " minutes of the local day are left and the test needs " + TIME_BUDGET.toMinutes()
                + " to book and record a donation today; run the intake tests earlier in the local day");
    }

    /** A place of another day, only used to wait for the projection and to test the eligibility afterwards. */
    private static Slot otherDaySlot(String token) {
        LocalDate today = LocalDate.now(AppointmentsApi.ECUADOR);
        List<Slot> slots = api.freeSlots(token, pointId).stream()
                .filter(s -> !s.startsAt().atZone(AppointmentsApi.ECUADOR).toLocalDate().equals(today)).toList();
        assertThat(slots).as("free slots of the other days").isNotEmpty();
        return slots.get(slots.size() - 1);
    }

    /** The first slot of today at least MIN_AHEAD_MINUTES ahead, so it cannot start before the booking is made. */
    private static Slot todaySlot(String token) {
        Instant earliest = Instant.now().plus(Duration.ofMinutes(MIN_AHEAD_MINUTES));
        LocalDate today = LocalDate.now(AppointmentsApi.ECUADOR);
        return api.freeSlots(token, pointId).stream()
                .filter(s -> s.startsAt().isAfter(earliest))
                .filter(s -> s.startsAt().atZone(AppointmentsApi.ECUADOR).toLocalDate().equals(today))
                .findFirst().orElseThrow(() -> new IllegalStateException("No slot of today at least "
                        + MIN_AHEAD_MINUTES + " minutes ahead: the local day is over"));
    }

    /**
     * Books a slot of today as soon as the donor's registration reaches ms-appointments. Until then the only
     * accepted answer is the documented 409 {@code donor-not-ready} with {@code Retry-After: 5}.
     */
    private static String bookToday(String donorToken) {
        Slot slot = todaySlot(donorToken);
        String key = UUID.randomUUID().toString();
        String[] appointmentId = {null};
        await().atMost(AWAIT_MAX).pollInterval(POLL).pollInSameThread()
                .alias("the registration of the donor reaches ms-appointments").until(() -> {
                    Response res = api.book(donorToken, slot.id(), key);
                    if (res.statusCode() == 201) {
                        assertThat(res.<String>path("status")).isEqualTo("BOOKED");
                        appointmentId[0] = res.path("id");
                        return true;
                    }
                    AppointmentsApi.assertDonorNotReady(res);
                    return false;
                });
        return appointmentId[0];
    }

    private static Response registered(E2eEnvironment.Stack stack, String donorToken) {
        Response me = given().baseUri(stack.gateway()).auth().oauth2(donorToken).get("/api/v1/donors/me");
        assertThat(me.statusCode()).as("register the donor").isEqualTo(200);
        return me;
    }

    private static void completeProfile(E2eEnvironment.Stack stack, String donorToken, Response me, String sex) {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("birthDate", "1990-05-15");
        profile.put("sex", sex);
        Response saved = given().baseUri(stack.gateway()).auth().oauth2(donorToken).contentType(ContentType.JSON)
                .header("If-Match", me.header("ETag")).body(profile).put("/api/v1/donors/me");
        assertThat(saved.statusCode()).as("save the profile: %s", saved.asString()).isEqualTo(200);
        assertThat(saved.<Boolean>path("profileComplete")).isTrue();
    }

    /**
     * The interval ms-donors applies between donations (RN-01). It is an explicit e2e property, not the services'
     * DONORS_MIN_INTERVAL_* variables (the test JVM does not see the services' environment). The defaults are the
     * documented ones: P3M for men and P4M for women. A stack configured with other intervals needs
     * {@code -De2e.donors.min-interval.male=...} and {@code -De2e.donors.min-interval.female=...}.
     */
    private static Period minInterval(String sex) {
        boolean male = "MALE".equals(sex);
        String configured = System.getProperty(male ? "e2e.donors.min-interval.male" : "e2e.donors.min-interval.female");
        return Period.parse(configured == null || configured.isBlank() ? (male ? "P3M" : "P4M") : configured);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"MALE", "FEMALE"})
    void e2e_hu03_sc2_completeProfile_bookToday_recordDonation_thenNotEligibleUntilTheInterval(String sex,
            E2eEnvironment.Stack stack) {
        assumeTimeLeftToday();
        E2eEnvironment.Stack.Account donor = stack.newDonor();
        String token = donor.token();
        Response me = registered(stack, token);
        completeProfile(stack, token, me, sex);

        String staff = stack.recruitment().token();
        String appointmentId = bookToday(token);

        // The staff member records the donation; the projection may still carry the incomplete profile for a moment.
        String key = UUID.randomUUID().toString();
        Response[] recorded = {null};
        await().atMost(AWAIT_MAX).pollInterval(POLL).pollInSameThread()
                .alias("the profile of the donor reaches ms-appointments").until(() -> {
                    Response res = api.recordDonation(staff, appointmentId, key);
                    if (res.statusCode() == 201) {
                        recorded[0] = res;
                        return true;
                    }
                    String code = AppointmentsApi.problemCode(res);
                    boolean lag = (res.statusCode() == 409 && "donor-not-ready".equals(code))
                            || (res.statusCode() == 422 && "profile-incomplete".equals(code));
                    assertThat(lag).as("only projection lag is accepted while waiting, got %d %s", res.statusCode(), code)
                            .isTrue();
                    return false;
                });
        Response donation = recorded[0];
        assertThat(donation.<String>path("appointmentId")).isEqualTo(appointmentId);
        assertThat(donation.<String>path("donorId")).isEqualTo(me.<String>path("id"));
        assertThat(donation.<String>path("pointId")).isEqualTo(pointId);
        assertThat(donation.header("ETag")).isNotBlank();
        String donationId = donation.path("donationId");
        LocalDate donatedOn = OffsetDateTime.parse(donation.<String>path("donatedAt")).toInstant()
                .atZone(AppointmentsApi.ECUADOR).toLocalDate();

        // The same key again is a retry: the stored donation, nothing new.
        Response replay = api.recordDonation(staff, appointmentId, key);
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(replay.<String>path("donationId")).isEqualTo(donationId);

        // Staff see the appointment as COMPLETED with its donation.
        Response intake = api.intakeList(staff, pointId, donatedOn.toString());
        assertThat(intake.statusCode()).isEqualTo(200);
        assertThat(intake.<List<String>>path("items.findAll { it.appointmentId == '" + appointmentId + "' }.status"))
                .containsExactly("COMPLETED");
        assertThat(intake.<List<String>>path("items.findAll { it.appointmentId == '" + appointmentId + "' }.donationId"))
                .containsExactly(donationId);

        // appointments.donation.recorded -> ms-donors -> donors.eligibility.changed -> ms-appointments: booking again
        // ends in 422 not-eligible with the date the interval of the donor's sex allows. Until the event has been
        // projected a booking may still succeed; it is cancelled at once so the next attempt is not "already-booked".
        LocalDate expectedNext = donatedOn.plus(minInterval(sex));
        Slot later = otherDaySlot(token);
        Response[] refused = {null};
        await().atMost(AWAIT_MAX).pollInterval(POLL).pollInSameThread()
                .alias("the donation makes the donor not eligible in ms-appointments").until(() -> {
                    Response res = api.book(token, later.id(), UUID.randomUUID().toString());
                    if (res.statusCode() == 201) {
                        assertThat(api.cancel(token, res.path("id")).statusCode()).as("cancel of the stray booking")
                                .isEqualTo(204);
                        return false;
                    }
                    refused[0] = res;
                    return true;
                });
        assertThat(refused[0].statusCode()).as(refused[0].asString()).isEqualTo(422);
        assertThat(AppointmentsApi.problemCode(refused[0])).isEqualTo("not-eligible");
        assertThat(LocalDate.parse(refused[0].<String>path("nextEligibleDate"))).isEqualTo(expectedNext);

        // ... and ms-donors shows the last donation and the same next date in the data export of the donor.
        await().atMost(AWAIT_MAX).pollInterval(POLL).pollInSameThread()
                .alias("ms-donors stores the donation of ms-appointments").untilAsserted(() -> {
                    Response export = given().baseUri(stack.gateway()).auth().oauth2(token)
                            .get("/api/v1/donors/me/export");
                    assertThat(export.statusCode()).isEqualTo(200);
                    assertThat(export.<String>path("lastDonationDate")).isEqualTo(donatedOn.toString());
                    assertThat(export.<String>path("nextEligibleDate")).isEqualTo(expectedNext.toString());
                });
    }

    @Test
    void e2e_hu03_sc3_incompleteProfile_intakeIsRefusedWithProfileIncomplete(E2eEnvironment.Stack stack) {
        assumeTimeLeftToday();
        E2eEnvironment.Stack.Account donor = stack.newDonor();
        String token = donor.token();
        registered(stack, token);    // registered, profile left empty (no birth date, no sex)

        String appointmentId = bookToday(token);

        Response refused = api.recordDonation(stack.recruitment().token(), appointmentId, UUID.randomUUID().toString());
        assertThat(refused.statusCode()).as(refused.asString()).isEqualTo(422);
        assertThat(AppointmentsApi.problemCode(refused)).isEqualTo("profile-incomplete");

        // Nothing was recorded: the appointment is still BOOKED on the intake list.
        Response intake = api.intakeList(stack.recruitment().token(), pointId,
                LocalDate.now(AppointmentsApi.ECUADOR).toString());
        assertThat(intake.<List<String>>path("items.findAll { it.appointmentId == '" + appointmentId + "' }.status"))
                .containsExactly("BOOKED");
    }

    @Test
    void e2e_hu03_intakeEndpoints_withADonorToken_return403(E2eEnvironment.Stack stack) {
        String token = stack.newDonor().token();

        Response record = given().baseUri(stack.gateway()).auth().oauth2(token)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .post("/api/v1/appointments/" + UUID.randomUUID() + "/donation");
        assertThat(record.statusCode()).isEqualTo(403);

        Response list = api.intakeList(token, pointId, LocalDate.now(AppointmentsApi.ECUADOR).toString());
        assertThat(list.statusCode()).isEqualTo(403);
    }
}
