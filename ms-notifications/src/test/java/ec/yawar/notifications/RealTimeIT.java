package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.domain.message.Audience;
import ec.yawar.notifications.domain.message.Kind;
import ec.yawar.notifications.domain.message.Message;
import ec.yawar.notifications.interfaces.realtime.RealTime;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** The protocol of docs/asyncapi/ms-notifications.yaml, with a real client. */
class RealTimeIT extends ApiIT {

    private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");

    @LocalServerPort int port;
    @Autowired RealTime realTime;
    @Autowired Messages messages;
    @Autowired StringRedisTemplate redis;
    @Autowired TransactionTemplate tx;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<Client> clients = new ArrayList<>();

    @BeforeEach
    void theClockStands() {
        CLOCK.stopAt(NOW);
        when(jwtDecoder.decode(anyString())).thenThrow(new BadJwtException("not a token of the tests"));
    }

    @AfterEach
    void everybodyLeaves() {
        clients.forEach(c -> c.socket.abort());
        http.close();
    }

    @Test
    void afterTheTokenItSaysReadyAndHowManyAreUnread() {
        Donor donor = donor();
        tell(donor, "before");

        Client client = open();
        client.auth(token(donor.user(), NOW.plusSeconds(300), null, "donor"));

        JsonNode ready = client.next("ready");
        assertThat(ready.path("expiresAt").asString()).isEqualTo("2027-01-01T12:05:00Z");
        assertThat(client.next("unread-count").path("unread").asInt()).isEqualTo(1);
    }

    @Test
    void aNewMessageReachesItsDonorAndNobodyElse() {
        Donor one = donor();
        Donor other = donor();
        Client first = connect(one.user(), null, "donor");
        Client sameInAnotherTab = connect(one.user(), null, "donor");
        Client second = connect(other.user(), null, "donor");

        tell(one, "for one");
        for (Client client : List.of(first, sameInAnotherTab)) {
            JsonNode message = client.next("notification").path("notification");
            assertThat(message.path("title").asString()).isEqualTo("for one");
            assertThat(message.path("readAt").isNull()).isTrue();
            assertThat(message.path("createdAt").asString()).isEqualTo(NOW.toString());
            assertThat(client.next("unread-count").path("unread").asInt()).isEqualTo(1);
        }
        tell(other, "for the other");
        assertThat(second.next("notification").at("/notification/title").asString()).isEqualTo("for the other");
    }

    @Test
    void theStaffReceivesWhatIsOfItsRoleAndItsHospital() {
        Client north = connect("n" + UUID.randomUUID(), "hospital-norte", "hospital");
        Client south = connect("s" + UUID.randomUUID(), "hospital-sur", "hospital");
        Client logistics = connect("l" + UUID.randomUUID(), null, "logistics");

        staff("for the north", Audience.hospital("hospital-norte"));
        staff("for the south", Audience.hospital("hospital-sur"));
        staff("for logistics", Audience.role("logistics"));

        assertThat(north.next("notification").at("/notification/title").asString()).isEqualTo("for the north");
        assertThat(south.next("notification").at("/notification/title").asString()).isEqualTo("for the south");
        assertThat(logistics.next("notification").at("/notification/title").asString()).isEqualTo("for logistics");
    }

    @Test
    void aDonorKnownAfterConnectingReceivesTheirMessages() {
        Donor late = unknownDonor();
        Client client = connect(late.user(), null, "donor");
        donors.change(late.id(), r -> r.withEligibility(late.user(), true, 0));

        tell(late, "welcome");

        assertThat(client.next("notification").at("/notification/title").asString()).isEqualTo("welcome");
    }

    @Test
    void readingInOneTabChangesTheNumberInTheOther() throws Exception {
        Donor donor = donor();
        tell(donor, "one");
        tell(donor, "two");
        Client tab = connect(donor.user(), null, "donor");

        UUID id = jdbc.sql("SELECT id FROM notification WHERE audiences @> ARRAY[?]::text[] AND title = 'one'")
                .param("donor:" + donor.id()).query(UUID.class).single();
        call(post(BASE + "/" + id + "/read"), donor.token());
        assertThat(tab.next("unread-count").path("unread").asInt()).isEqualTo(1);

        call(post(BASE + "/read-all"), donor.token());
        assertThat(tab.next("unread-count").path("unread").asInt()).isZero();
    }

    /** The other replica wrote the message and only told Redis, with ids and never the text. */
    @Test
    void whatAnotherReplicaWritesArrivesToo() {
        Donor donor = donor();
        Client client = connect(donor.user(), null, "donor");
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO notification (id, source, audiences, kind, title, body, created_at) "
                        + "VALUES (?, ?, ARRAY[?]::text[], 'DONATION_THANKS', 'from the other', 'b', now())")
                .params(id, id.toString(), "donor:" + donor.id()).update();

        redis.convertAndSend("notifications:changes",
                "{\"message\":\"%s\",\"audiences\":[\"donor:%s\"],\"userId\":null}".formatted(id, donor.id()));

        assertThat(client.next("notification").at("/notification/title").asString()).isEqualTo("from the other");
    }

    @Test
    void aMessageThatWasNotWrittenIsNotTold() {
        Donor donor = donor();
        Client client = connect(donor.user(), null, "donor");

        tx.executeWithoutResult(t -> {
            tell(donor, "undone");
            t.setRollbackOnly();
        });
        tell(donor, "done");

        assertThat(client.next("notification").at("/notification/title").asString()).isEqualTo("done");
    }

    @ParameterizedTest
    @ValueSource(strings = {"hello", "[]", "{}", "{\"type\":\"auth\"}", "{\"type\":\"auth\",\"token\":\"\"}",
        "{\"type\":\"auth\",\"token\":7}", "{\"type\":\"hello\",\"token\":\"x\"}"})
    void aFirstFrameThatIsNotAuthIsRefused(String frame) {
        Client client = open();
        client.socket.sendText(frame, true);

        client.closesWith(4400, "invalid-message");
    }

    @Test
    void aBinaryOrAnEndlessFrameIsRefused() {
        Client binary = open();
        binary.socket.sendBinary(ByteBuffer.wrap(new byte[] {1}), true);
        binary.closesWith(4400, "invalid-message");

        Client endless = open();
        endless.socket.sendText("x".repeat(40_000), false);
        endless.closesWith(4400, "invalid-message");
    }

    @Test
    void theClientSaysNothingMoreAfterTheToken() {
        Client client = connect(donor().user(), null, "donor");
        client.socket.sendText("{\"type\":\"unread-count\"}", true);

        client.closesWith(4400, "invalid-message");
    }

    @Test
    void anInvalidOrExpiredTokenIsRefused() {
        Client invalid = open();
        invalid.auth("not-a-token");
        invalid.closesWith(4401, "unauthorized");

        Client expired = open();
        expired.auth(token("somebody", NOW, null, "donor"));
        expired.closesWith(4401, "unauthorized");
    }

    @Test
    void whoHasNoInboxIsRefused() {
        Client agent = open();
        agent.auth(token("agent", NOW.plusSeconds(300), null, "agent"));
        agent.closesWith(4403, "forbidden");

        Client nowhere = open();
        nowhere.auth(token("nowhere", NOW.plusSeconds(300), null, "hospital"));
        nowhere.closesWith(4403, "forbidden");

        Client misspelt = open();
        misspelt.auth(token("misspelt", NOW.plusSeconds(300), "Hospital Norte", "hospital"));
        misspelt.closesWith(4403, "forbidden");
    }

    @Test
    void whoSaysNothingIsClosedAfterFiveSeconds() {
        Client silent = open();
        CLOCK.advance(Duration.ofMillis(4900));
        realTime.sweep();
        silent.isOpen();
        CLOCK.advance(Duration.ofMillis(100));
        realTime.sweep();

        silent.closesWith(4408, "auth-timeout");
    }

    @Test
    void theConnectionEndsWithTheToken() {
        Donor donor = donor();
        Client client = open();
        client.auth(token(donor.user(), NOW.plusSeconds(60), null, "donor"));
        client.next("ready");
        client.next("unread-count");
        CLOCK.advance(Duration.ofSeconds(59));
        realTime.sweep();
        tell(donor, "still here");
        client.next("notification");
        CLOCK.advance(Duration.ofSeconds(1));
        realTime.sweep();

        client.closesWith(4401, "unauthorized");
    }

    @Test
    void itPingsEveryThirtySeconds() throws Exception {
        Client client = connect(donor().user(), null, "donor");
        CLOCK.advance(Duration.ofSeconds(29));
        realTime.sweep();
        CLOCK.advance(Duration.ofSeconds(1));
        realTime.sweep();
        assertThat(client.pings.poll(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isNotNull();
        realTime.sweep();
        CLOCK.advance(Duration.ofSeconds(30));
        realTime.sweep();
        assertThat(client.pings.poll(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isNotNull();
        assertThat(client.pings).as("one each time").isEmpty();
    }

    private void tell(Donor donor, String title) {
        messages.toDonor(UUID.randomUUID().toString(), donor.id(),
                new Message(Kind.DONATION_THANKS, title, "body", null));
    }

    private void staff(String title, Audience audience) {
        messages.toStaff(UUID.randomUUID().toString(), List.of(audience),
                new Message(Kind.REQUEST_FAILED, title, "body", null));
    }

    private String token(String user, Instant expiresAt, String site, String... roles) {
        String value = "token-" + UUID.randomUUID();
        Jwt.Builder jwt = Jwt.withTokenValue(value).header("alg", "RS256").subject(user)
                .issuedAt(NOW.minusSeconds(3600)).expiresAt(expiresAt)
                .claim("realm_access", Map.of("roles", List.of(roles)));
        if (site != null) {
            jwt.claim("site", site);
        }
        doReturn(jwt.build()).when(jwtDecoder).decode(value);
        return value;
    }

    private Client connect(String user, String site, String role) {
        Client client = open();
        client.auth(token(user, NOW.plusSeconds(300), site, role));
        client.next("ready");
        client.next("unread-count");
        return client;
    }

    private Client open() {
        Client client = new Client();
        client.socket = http.newWebSocketBuilder().connectTimeout(PATIENCE)
                .buildAsync(URI.create("ws://localhost:" + port + "/ws"), client).join();
        clients.add(client);
        // The client can hear of the handshake before the server counts the time: the pong comes after both.
        client.isOpen();
        return client;
    }

    private final class Client implements WebSocket.Listener {

        final BlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
        final BlockingQueue<Boolean> pings = new LinkedBlockingQueue<>();
        final BlockingQueue<Boolean> pongs = new LinkedBlockingQueue<>();
        final CompletableFuture<String> closed = new CompletableFuture<>();
        private final StringBuilder text = new StringBuilder();
        WebSocket socket;

        void auth(String token) {
            socket.sendText("{\"type\":\"auth\",\"token\":\"" + token + "\"}", true).join();
        }

        /** The next frame has to be of that type: nothing that was not expected goes unseen. */
        JsonNode next(String type) {
            try {
                JsonNode frame = frames.poll(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
                assertThat(frame).as("waiting for %s; closed: %s", type, closed.getNow("no")).isNotNull();
                assertThat(frame.path("type").asString()).as(frame.toString()).isEqualTo(type);
                return frame;
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }

        void closesWith(int code, String reason) {
            assertThat(closed.orTimeout(PATIENCE.toSeconds(), TimeUnit.SECONDS).join())
                    .isEqualTo(code + " " + reason);
        }

        void isOpen() {
            socket.sendPing(ByteBuffer.wrap(new byte[] {1})).join();
            try {
                assertThat(pongs.poll(PATIENCE.toMillis(), TimeUnit.MILLISECONDS)).as("pong; closed: %s",
                        closed.getNow("no")).isNotNull();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                frames.add(codec.mapper().readTree(text.toString()));
                text.setLength(0);
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onPing(WebSocket ws, ByteBuffer message) {
            pings.add(true);
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onPong(WebSocket ws, ByteBuffer message) {
            pongs.add(true);
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
            closed.complete(code + " " + reason);
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            closed.complete("error " + error);
        }
    }
}
