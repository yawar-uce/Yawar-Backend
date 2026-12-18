package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The ms-appointments calls of the tests, through the API Gateway (never direct), plus the polling the asynchronous
 * steps need. Points created through it are closed by {@link #closeAll}, so a run leaves no open point behind.
 */
final class AppointmentsApi {

    static final ZoneId ECUADOR = ZoneId.of("America/Guayaquil");

    /** A bookable slot as the point lists it. */
    record Slot(String id, Instant startsAt, int capacity, int free) {
    }

    private final E2eEnvironment.Stack stack;
    private final List<String> pointIds = new CopyOnWriteArrayList<>();

    AppointmentsApi(E2eEnvironment.Stack stack) {
        this.stack = stack;
    }

    private RequestSpecification as(String token) {
        return given().baseUri(stack.gateway()).auth().oauth2(token);
    }

    /** The gateway answers 401/503 until it routes to ms-appointments: wait for three 200 in a row. */
    void awaitReachable(String token) {
        int[] successes = {0};
        await().atMost(Duration.ofSeconds(150)).pollInterval(Duration.ofSeconds(2)).pollInSameThread()
                .alias("GET /api/v1/donation-points through the gateway answers 200").until(() -> {
                    int status;
                    try {
                        status = as(token).queryParam("size", 1).get("/api/v1/donation-points").statusCode();
                    } catch (RuntimeException e) {
                        status = -1;
                    }
                    successes[0] = status == 200 ? successes[0] + 1 : 0;
                    return successes[0] >= 3;
                });
    }

    static Map<String, Object> schedule(DayOfWeek day, String opens, String closes, int slotMinutes, int capacity) {
        Map<String, Object> schedule = new LinkedHashMap<>();
        schedule.put("dayOfWeek", day.name());
        schedule.put("opens", opens);
        schedule.put("closes", closes);
        schedule.put("slotMinutes", slotMinutes);
        schedule.put("capacity", capacity);
        return schedule;
    }

    /** Creates a FIXED point with a random name; fails the test unless the answer is 201. Returns its id. */
    String createPoint(String staffToken, List<Map<String, Object>> schedules) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "FIXED");
        body.put("name", "e2e-point-" + UUID.randomUUID().toString().substring(0, 8));
        body.put("address", "Calle E2E y Prueba");
        body.put("lat", -0.2102);
        body.put("lon", -78.5043);
        body.put("schedules", schedules);
        Response res = as(staffToken).contentType(ContentType.JSON).body(body).post("/api/v1/donation-points");
        assertThat(res.statusCode()).as("create point: %s", res.asString()).isEqualTo(201);
        String id = res.path("id");
        pointIds.add(id);
        return id;
    }

    /** The slots of the point that still have places, by start (the point lists the next seven local days). */
    List<Slot> freeSlots(String token, String pointId) {
        Response res = as(token).get("/api/v1/donation-points/" + pointId);
        assertThat(res.statusCode()).as("get point").isEqualTo(200);
        List<Map<String, Object>> raw = res.path("freeSlots");
        List<Slot> slots = new ArrayList<>();
        for (Map<String, Object> s : raw) {
            slots.add(new Slot((String) s.get("id"), OffsetDateTime.parse((String) s.get("startsAt")).toInstant(),
                    (Integer) s.get("capacity"), (Integer) s.get("free")));
        }
        slots.sort(Comparator.comparing(Slot::startsAt));
        return slots;
    }

    Response book(String donorToken, String slotId, String idempotencyKey) {
        return as(donorToken).contentType(ContentType.JSON).header("Idempotency-Key", idempotencyKey)
                .body(Map.of("slotId", slotId)).post("/api/v1/appointments");
    }

    Response cancel(String donorToken, String appointmentId) {
        return as(donorToken).delete("/api/v1/appointments/" + appointmentId);
    }

    Response myAppointments(String donorToken) {
        return as(donorToken).queryParam("size", 50).get("/api/v1/appointments/me");
    }

    Response recordDonation(String staffToken, String appointmentId, String idempotencyKey) {
        return as(staffToken).header("Idempotency-Key", idempotencyKey)
                .post("/api/v1/appointments/" + appointmentId + "/donation");
    }

    Response intakeList(String staffToken, String pointId, String localDate) {
        return as(staffToken).queryParam("pointId", pointId).queryParam("date", localDate).queryParam("size", 50)
                .get("/api/v1/appointments");
    }

    /** The error code of a problem+json: the last segment of its {@code type}. */
    static String problemCode(Response res) {
        String type = res.path("type");
        return type == null ? null : type.substring(type.lastIndexOf('/') + 1);
    }

    /**
     * Waits until ms-appointments knows the donor (the projection fed by {@code donors.eligibility.changed}) by
     * booking and cancelling a place of {@code probeSlotId}, so the contested slots stay untouched. Until then the
     * documented answer is 409 {@code donor-not-ready} with {@code Retry-After: 5}; any other answer fails at once.
     */
    void awaitBookable(String donorToken, String probeSlotId) {
        String key = UUID.randomUUID().toString();
        String[] appointmentId = {null};
        await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofSeconds(3)).pollInSameThread()
                .alias("the eligibility of the donor reaches ms-appointments").until(() -> {
                    Response res = book(donorToken, probeSlotId, key);
                    if (res.statusCode() == 201) {
                        appointmentId[0] = res.path("id");
                        return true;
                    }
                    assertDonorNotReady(res);
                    return false;
                });
        assertThat(cancel(donorToken, appointmentId[0]).statusCode()).as("cancel of the probe booking").isEqualTo(204);
    }

    static void assertDonorNotReady(Response res) {
        assertThat(res.statusCode()).as("while the projection catches up: %s", res.asString()).isEqualTo(409);
        assertThat(problemCode(res)).isEqualTo("donor-not-ready");
        assertThat(res.header("Retry-After")).isEqualTo("5");
    }

    /** Closes every point created through this object (idempotent); open BOOKED appointments become POINT_CLOSED. */
    void closeAll(String staffToken) {
        for (String id : pointIds) {
            Response point = as(staffToken).get("/api/v1/donation-points/" + id);
            if (point.statusCode() != 200) {
                System.err.println("E2E CLEANUP: point " + id + " could not be read (" + point.statusCode() + ")");
                continue;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            for (String field : List.of("name", "address", "lat", "lon", "schedules", "validFrom", "validTo")) {
                body.put(field, point.path(field));
            }
            body.put("status", "CLOSED");
            Response closed = as(staffToken).contentType(ContentType.JSON).header("If-Match", point.header("ETag"))
                    .body(body).put("/api/v1/donation-points/" + id);
            if (closed.statusCode() != 200) {
                System.err.println("E2E CLEANUP FAILED, close point " + id + " by hand: " + closed.statusCode());
            }
        }
    }
}
