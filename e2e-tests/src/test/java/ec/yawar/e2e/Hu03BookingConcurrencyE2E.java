package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.e2e.AppointmentsApi.Slot;
import io.restassured.response.Response;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * HU-03 booking through the whole chain (Keycloak token, API Gateway, ms-appointments, PostgreSQL), with the donors
 * registered in ms-donors and their eligibility reaching ms-appointments over RabbitMQ.
 *
 * <p>One point of this run, open every day of the week, with two kinds of slot at 08:00 and 10:00: a small
 * "contested" slot (capacity {@value #CAPACITY}) and a big "open" one (capacity 100). The latest slot of each is
 * used, six days ahead, so the result never depends on the time of day. Donors are made bookable through the open
 * slot (book and cancel), so the contested one is only ever taken by the race itself.
 */
@ExtendWith(E2eEnvironment.class)
class Hu03BookingConcurrencyE2E {

    private static final int CAPACITY = 3;
    private static final int EXTRA = 4;
    private static final int OPEN_CAPACITY = 100;

    private static AppointmentsApi api;
    private static String pointId;

    @BeforeAll
    static void createPoint(E2eEnvironment.Stack stack) {
        api = new AppointmentsApi(stack);
        String staff = stack.recruitment().token();
        api.awaitReachable(staff);
        List<Map<String, Object>> schedules = new ArrayList<>();
        for (DayOfWeek day : DayOfWeek.values()) {
            schedules.add(AppointmentsApi.schedule(day, "08:00", "09:00", 60, CAPACITY));
            schedules.add(AppointmentsApi.schedule(day, "10:00", "11:00", 60, OPEN_CAPACITY));
        }
        pointId = api.createPoint(staff, schedules);
    }

    @AfterAll
    static void closePoint(E2eEnvironment.Stack stack) {
        if (api != null) {
            api.closeAll(stack.recruitment().token());
        }
    }

    private static Slot latestSlot(E2eEnvironment.Stack stack, int capacity) {
        List<Slot> slots = api.freeSlots(stack.recruitment().token(), pointId).stream()
                .filter(s -> s.capacity() == capacity).toList();
        assertThat(slots).as("free slots of capacity %d", capacity).isNotEmpty();
        return slots.get(slots.size() - 1);
    }

    /** A donor registered in ms-donors (first GET /donors/me) whose eligibility already reached ms-appointments. */
    private static E2eEnvironment.Stack.Account bookableDonor(E2eEnvironment.Stack stack, Slot openSlot) {
        E2eEnvironment.Stack.Account donor = stack.newDonor();
        Response me = given().baseUri(stack.gateway()).auth().oauth2(donor.token()).get("/api/v1/donors/me");
        assertThat(me.statusCode()).as("register the donor").isEqualTo(200);
        api.awaitBookable(donor.token(), openSlot.id());
        return donor;
    }

    @Test
    void e2e_hu03_sc1_moreDonorsThanPlaces_exactlyCapacityBook_restGetSlotFull(E2eEnvironment.Stack stack)
            throws Exception {
        Slot contested = latestSlot(stack, CAPACITY);
        Slot open = latestSlot(stack, OPEN_CAPACITY);
        int donorCount = CAPACITY + EXTRA;
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < donorCount; i++) {
            tokens.add(bookableDonor(stack, open).token());
        }

        // All donors fire at the same instant: every thread is ready before the gate opens.
        ExecutorService pool = Executors.newFixedThreadPool(donorCount);
        CountDownLatch ready = new CountDownLatch(donorCount);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Response>> results = new ArrayList<>();
        try {
            for (String token : tokens) {
                results.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return api.book(token, contested.id(), UUID.randomUUID().toString());
                }));
            }
            assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            Map<String, Integer> outcomes = new TreeMap<>();
            List<String> winners = new ArrayList<>();
            for (int i = 0; i < donorCount; i++) {
                Response res = results.get(i).get(60, TimeUnit.SECONDS);
                String outcome = res.statusCode() == 201 ? "201" : res.statusCode() + " " + AppointmentsApi.problemCode(res);
                outcomes.merge(outcome, 1, Integer::sum);
                if (res.statusCode() == 201) {
                    winners.add(tokens.get(i));
                }
            }
            // Exactly the capacity wins (201); everybody else gets the documented 409 slot-full; no 5xx, no 503.
            assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(
                    "201", CAPACITY, "409 slot-full", EXTRA));

            assertThat(api.freeSlots(stack.recruitment().token(), pointId))
                    .as("the slot has no free place left, so it is not offered any more")
                    .extracting(Slot::id).doesNotContain(contested.id());
            for (String winner : winners) {
                Response mine = api.myAppointments(winner);
                assertThat(mine.<List<String>>path("items.findAll { it.status == 'BOOKED' }.slotId"))
                        .containsExactly(contested.id());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void e2e_hu03_sc1_repeatedPostWithTheSameIdempotencyKey_returnsTheSameAppointment(E2eEnvironment.Stack stack) {
        Slot open = latestSlot(stack, OPEN_CAPACITY);
        Slot contested = latestSlot(stack, CAPACITY);
        E2eEnvironment.Stack.Account donor = bookableDonor(stack, open);
        String token = donor.token();
        String key = UUID.randomUUID().toString();

        Response first = api.book(token, open.id(), key);
        assertThat(first.statusCode()).as(first.asString()).isEqualTo(201);
        String appointmentId = first.path("id");
        assertThat(first.header("Location")).endsWith("/" + appointmentId);

        for (int i = 0; i < 3; i++) {
            Response replay = api.book(token, open.id(), key);
            assertThat(replay.statusCode()).as("replay %d", i).isEqualTo(201);
            assertThat(replay.<String>path("id")).isEqualTo(appointmentId);
            assertThat(replay.header("Location")).isEqualTo(first.header("Location"));
        }
        assertThat(api.myAppointments(token).<List<String>>path("items.findAll { it.status == 'BOOKED' }.id"))
                .as("the replays took no second place").containsExactly(appointmentId);

        Response otherSlot = api.book(token, contested.id(), key);
        assertThat(otherSlot.statusCode()).isEqualTo(422);
        assertThat(AppointmentsApi.problemCode(otherSlot)).isEqualTo("idempotency-key-reused");

        // Hand the place back, as the probe of the other tests does.
        assertThat(api.cancel(token, appointmentId).statusCode()).isEqualTo(204);
    }
}
