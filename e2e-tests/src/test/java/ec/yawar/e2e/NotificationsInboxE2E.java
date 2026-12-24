package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ec.yawar.e2e.AppointmentsApi.Slot;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.DayOfWeek;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * ms-notifications through the API Gateway (YAW-392): who may use it, and that a booking made in ms-appointments ends in
 * the inbox of the donor, in their mailbox and in the page they have open.
 *
 * <p>ms-notifications is an optional compose profile ({@code make up PROFILE="platform notifications"}). Without it the
 * route answers 503 and the tests are skipped, unless {@code E2E_REQUIRE_NOTIFICATIONS=true} makes its absence a failure.
 * No message leaves the machine: the mail server is Mailpit and there is no Telegram bot. {@code MAILPIT_URL=none} leaves
 * the mail out.
 */
@ExtendWith(E2eEnvironment.class)
class NotificationsInboxE2E {

    private static final String BASE = "/api/v1/notifications";
    private static final String COUNT = BASE + "/unread-count";
    private static final String SETTINGS = BASE + "/settings";
    private static final String DELIVERIES = BASE + "/deliveries";
    private static final String CONTACT_REQUESTS = BASE + "/contact-requests";
    private static final boolean REQUIRED = "true".equals(System.getenv("E2E_REQUIRE_NOTIFICATIONS"));
    /** After a start the gateway may still be learning where the service is (Eureka); a run without it goes on soon. */
    private static final Duration REACHABLE = Duration.ofSeconds(REQUIRED ? 120 : 10);
    private static final Duration ARRIVES = Duration.ofSeconds(60);
    /** Under the limit of 60 requests a minute per user. */
    private static final Duration POLL = Duration.ofSeconds(2);

    private static AppointmentsApi appointments;

    @BeforeAll
    static void requireNotifications(E2eEnvironment.Stack stack) {
        String logistics = stack.newLogistics().token();
        int[] last = {-1};
        try {
            await().atMost(REACHABLE).pollInterval(POLL).until(() -> {
                last[0] = get(stack, logistics, COUNT).statusCode();
                // Anything but "not there yet" ends the wait: a 401 or a 403 is a failure, not a reason to skip.
                return last[0] != 503;
            });
        } catch (ConditionTimeoutException e) {
            String reason = "ms-notifications is not reachable through the gateway (GET " + COUNT + " answered " + last[0]
                    + "): start the compose profile notifications";
            if (REQUIRED) {
                throw new IllegalStateException(reason, e);
            }
            Assumptions.abort(reason);
        }
        assertThat(last[0]).as("GET %s as logistics", COUNT).isEqualTo(200);
        appointments = new AppointmentsApi(stack);
        appointments.awaitReachable(stack.recruitment().token());
    }

    @AfterAll
    static void closePoints(E2eEnvironment.Stack stack) {
        if (appointments != null) {
            appointments.closeAll(stack.recruitment().token());
        }
    }

    @Test
    void e2e_notifications_withoutTokenIs401_andWithoutRoleIs403(E2eEnvironment.Stack stack) {
        assertAll(Stream.of(BASE, COUNT, SETTINGS, DELIVERIES, CONTACT_REQUESTS + "?donorId=" + UUID.randomUUID())
                .flatMap(path -> Stream.of(
                        () -> assertThat(given().baseUri(stack.gateway()).get(path).statusCode())
                                .as("GET %s without a token", path).isEqualTo(401),
                        () -> assertThat(get(stack, stack.noDonorToken, path).statusCode())
                                .as("GET %s without a role", path).isEqualTo(403))));
    }

    @Test
    void e2e_notifications_eachRoleHasItsOwn(E2eEnvironment.Stack stack) {
        // Every account of the tests is also a donor: the settings are shown with the ones of a real donor below.
        String donor = stack.newDonor().token();
        String auditor = stack.newStaff("auditor").token();
        String contact = CONTACT_REQUESTS + "?donorId=" + UUID.randomUUID();

        assertThat(get(stack, donor, DELIVERIES).statusCode()).as("deliveries as donor").isEqualTo(403);
        assertThat(get(stack, donor, contact).statusCode()).as("contact requests as donor").isEqualTo(403);
        assertThat(get(stack, auditor, DELIVERIES).statusCode()).as("deliveries as auditor").isEqualTo(200);
        assertThat(get(stack, auditor, contact).statusCode()).as("contact requests as auditor").isEqualTo(403);
    }

    @Test
    void e2e_notifications_aBooking_reachesTheOpenPageTheInboxAndTheMail(E2eEnvironment.Stack stack) throws Exception {
        E2eEnvironment.Stack.Account donor = stack.newDonor();
        Response profile = get(stack, donor.token(), "/api/v1/donors/me");
        assertThat(profile.statusCode()).as("register the donor").isEqualTo(200);
        String donorId = profile.path("id");
        // The address is the one of the token of the donor: known since they open their settings.
        Response settings = await().atMost(ARRIVES).pollInterval(POLL)
                .until(() -> get(stack, donor.token(), SETTINGS), seen -> seen.statusCode() == 200);
        assertThat((String) settings.path("donorId")).isEqualTo(donorId);
        assertThat((String) settings.path("effectiveChannel")).isEqualTo("EMAIL");

        try (Page page = Page.open(stack, donor.token())) {
            assertThat(page.next("ready").path("expiresAt").asText()).isNotBlank();
            assertThat(page.next("unread-count").path("unread").asInt()).isZero();

            book(stack, donor.token());

            assertThat(page.next("notification").at("/notification/kind").asText()).isEqualTo("APPOINTMENT_BOOKED");
            assertThat(page.next("unread-count").path("unread").asInt()).isEqualTo(1);
        }

        Response inbox = get(stack, donor.token(), BASE + "?unread=true");
        assertThat(inbox.<List<String>>path("items.kind")).containsExactly("APPOINTMENT_BOOKED");
        assertThat((String) inbox.path("items[0].body")).contains("Calle E2E y Prueba");

        String auditor = stack.newStaff("auditor").token();
        Response sent = await().atMost(ARRIVES).pollInterval(POLL)
                .until(() -> get(stack, auditor, DELIVERIES + "?donorId=" + donorId),
                        seen -> seen.<List<String>>path("items.status").contains("SENT"));
        assertThat((String) sent.path("items[0].channel")).isEqualTo("EMAIL");
        assertThat(sent.asString()).as("the log of deliveries has no address").doesNotContain(donor.email);
        String mailpit = ColdChainConfig.fromEnvironment().mailpitUrl();
        if (mailpit != null) {
            assertThat(new MailpitClient(mailpit).countTo(donor.email)).as("mails to the donor").isEqualTo(1);
        }

        given().baseUri(stack.gateway()).auth().oauth2(donor.token())
                .post(BASE + "/" + inbox.path("items[0].id") + "/read").then().statusCode(204);
        assertThat((Integer) get(stack, donor.token(), COUNT).path("unread")).isZero();
    }

    @Test
    void e2e_notifications_anAdministratorAsksADonorToContactTheBloodBank_once(E2eEnvironment.Stack stack) {
        E2eEnvironment.Stack.Account donor = stack.newDonor();
        String donorId = get(stack, donor.token(), "/api/v1/donors/me").path("id");
        await().atMost(ARRIVES).pollInterval(POLL)
                .until(() -> get(stack, donor.token(), SETTINGS).statusCode() == 200);
        String administrator = stack.newStaff("administrator").token();
        String key = UUID.randomUUID().toString();

        Response first = askToContact(stack, administrator, donorId, key);
        Response again = askToContact(stack, administrator, donorId, key);

        assertThat(first.statusCode()).as(first.asString()).isEqualTo(201);
        assertThat((String) again.path("id")).isEqualTo(first.path("id"));
        await().atMost(ARRIVES).pollInterval(POLL)
                .until(() -> get(stack, donor.token(), BASE).<List<String>>path("items.kind")
                        .equals(List.of("CONTACT_BLOOD_BANK")));
    }

    private static Response askToContact(E2eEnvironment.Stack stack, String token, String donorId, String key) {
        return given().baseUri(stack.gateway()).auth().oauth2(token).contentType(ContentType.JSON)
                .header("Idempotency-Key", key).body(Map.of("donorId", donorId)).post(CONTACT_REQUESTS);
    }

    /** Books the last free place of a new point: days ahead, so no reminder is due during the test. */
    private static void book(E2eEnvironment.Stack stack, String donorToken) {
        String staff = stack.recruitment().token();
        String point = appointments.createPoint(staff, Stream.of(DayOfWeek.values())
                .map(day -> AppointmentsApi.schedule(day, "08:00", "09:00", 60, 5)).toList());
        List<Slot> slots = appointments.freeSlots(donorToken, point);
        String slot = slots.get(slots.size() - 1).id();
        String key = UUID.randomUUID().toString();
        await().atMost(ARRIVES).pollInterval(Duration.ofSeconds(3)).pollInSameThread().until(() -> {
            Response booked = appointments.book(donorToken, slot, key);
            if (booked.statusCode() == 201) {
                return true;
            }
            AppointmentsApi.assertDonorNotReady(booked);
            return false;
        });
    }

    private static Response get(E2eEnvironment.Stack stack, String token, String path) {
        return given().baseUri(stack.gateway()).auth().oauth2(token).get(path);
    }

    /** An open page of the web app: the WebSocket of docs/asyncapi/ms-notifications.yaml, through the gateway. */
    private static final class Page implements WebSocket.Listener, AutoCloseable {

        private static final ObjectMapper JSON = new ObjectMapper();

        private final BlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
        private final StringBuilder part = new StringBuilder();
        private final HttpClient http = HttpClient.newHttpClient();
        private WebSocket socket;

        static Page open(E2eEnvironment.Stack stack, String token) {
            Page page = new Page();
            page.socket = page.http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                    .buildAsync(URI.create(stack.gateway().replaceFirst("^http", "ws") + "/ws"), page).join();
            page.socket.sendText("{\"type\":\"auth\",\"token\":\"" + token + "\"}", true).join();
            return page;
        }

        @Override
        public CompletionStage<?> onText(WebSocket from, CharSequence data, boolean last) {
            part.append(data);
            if (last) {
                try {
                    frames.add(JSON.readTree(part.toString()));
                } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                    throw new IllegalStateException("a frame that is not JSON", e);
                } finally {
                    part.setLength(0);
                }
            }
            from.request(1);
            return null;
        }

        /** The next frame, which must be of that type. */
        JsonNode next(String type) throws InterruptedException {
            JsonNode frame = frames.poll(ARRIVES.toSeconds(), TimeUnit.SECONDS);
            assertThat(frame).as("a frame `%s`", type).isNotNull();
            assertThat(frame.path("type").asText()).as("%s", frame).isEqualTo(type);
            return frame;
        }

        @Override
        public void close() {
            socket.abort();
            http.close();
        }
    }
}
