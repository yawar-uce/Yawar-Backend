package ec.yawar.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.ContextConfiguration;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/** {@code /ws} reaches ms-notifications (YAW-378). The stand-in repeats each frame that it receives. */
@ContextConfiguration(initializers = WebSocketRouteIT.EchoInsteadOfWireMock.class)
class WebSocketRouteIT extends GatewayRedisITSupport {

    private static final DisposableServer ECHO = HttpServer.create().port(0).host("localhost")
            .route(r -> r.ws("/ws", (in, out) -> out.sendString(in.receive().asString()))).bindNow();

    /** Runs after the properties of the base class, so it wins. */
    static class EchoInsteadOfWireMock implements ApplicationContextInitializer<ConfigurableApplicationContext> {

        @Override
        public void initialize(ConfigurableApplicationContext context) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("echo", Map.of(
                    "spring.cloud.discovery.client.simple.instances.ms-notifications[0].uri",
                    "http://localhost:" + ECHO.port())));
        }
    }

    @LocalServerPort int port;

    @AfterAll
    static void stop() {
        ECHO.disposeNow();
    }

    /** The token goes in the first frame, so the handshake has none; the time limit of a request is 2 s. */
    @Test
    void itIsOpenedWithoutATokenAndLastsLongerThanTheTimeLimitOfARequest() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        try (HttpClient http = HttpClient.newHttpClient()) {
            WebSocket socket = http.newWebSocketBuilder()
                    .buildAsync(URI.create("ws://localhost:" + port + "/ws"), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                            frames.add(data.toString());
                            ws.request(1);
                            return null;
                        }
                    }).join();
            socket.sendText("first", true).join();
            assertThat(frames.poll(10, TimeUnit.SECONDS)).isEqualTo("first");
            assertThat(frames.poll(2500, TimeUnit.MILLISECONDS)).isNull();
            socket.sendText("second", true).join();
            assertThat(frames.poll(10, TimeUnit.SECONDS)).isEqualTo("second");
            socket.abort();
        }
    }

    /** A browser always says which page opens the socket; a Java client, like the one of the test above, does not. */
    @Test
    void aBrowserOpensItFromThePageOfTheWebApp() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        try (HttpClient http = HttpClient.newHttpClient()) {
            WebSocket socket = http.newWebSocketBuilder().header("Origin", "http://localhost:5173")
                    .buildAsync(URI.create("ws://localhost:" + port + "/ws"), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                            frames.add(data.toString());
                            ws.request(1);
                            return null;
                        }
                    }).join();
            socket.sendText("from a browser", true).join();
            assertThat(frames.poll(10, TimeUnit.SECONDS)).isEqualTo("from a browser");
            socket.abort();
        }
    }

    /** The same list as CORS: a page of another site is still refused. */
    @Test
    void aPageOfAnotherSiteDoesNotOpenIt() {
        try (HttpClient http = HttpClient.newHttpClient()) {
            assertThat(http.newWebSocketBuilder().header("Origin", "https://other.example")
                    .buildAsync(URI.create("ws://localhost:" + port + "/ws"), new WebSocket.Listener() { }))
                    .failsWithin(10, TimeUnit.SECONDS).withThrowableThat()
                    .havingCause().isInstanceOf(java.net.http.WebSocketHandshakeException.class)
                    .satisfies(refused -> assertThat(((java.net.http.WebSocketHandshakeException) refused)
                            .getResponse().statusCode()).isEqualTo(403));
        }
    }

    @Test
    void onlyThatPathIsOpen() {
        client.get().uri("/ws/other").exchange().expectStatus().isUnauthorized();
        client.post().uri("/ws").header("Authorization", "Bearer " + token(KEY, UUID.randomUUID().toString(), ISSUER,
                List.of("yawar-api"), List.of("administrator"), 300)).exchange().expectStatus().isForbidden();
    }
}
