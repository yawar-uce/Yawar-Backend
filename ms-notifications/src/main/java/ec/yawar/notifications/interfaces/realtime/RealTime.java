package ec.yawar.notifications.interfaces.realtime;

import ec.yawar.notifications.application.RefusedException;
import ec.yawar.notifications.application.inbox.Inbox;
import ec.yawar.notifications.application.inbox.InboxChange;
import ec.yawar.notifications.application.inbox.InboxWatcher;
import ec.yawar.notifications.application.inbox.Reader;
import ec.yawar.notifications.domain.message.Audience;
import ec.yawar.notifications.interfaces.rest.NotificationPageResponse;
import ec.yawar.notifications.interfaces.rest.Readers;
import jakarta.websocket.Session;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The connections of {@code /ws} (docs/asyncapi/ms-notifications.yaml). They only save a reload: what they send is read
 * from the inbox with the audiences of the token, so nobody receives what they could not read there.
 */
@Component
public class RealTime extends AbstractWebSocketHandler implements InboxWatcher {

    static final CloseStatus INVALID_MESSAGE = new CloseStatus(4400, "invalid-message");
    static final CloseStatus UNAUTHORIZED = new CloseStatus(4401, "unauthorized");
    static final CloseStatus FORBIDDEN = new CloseStatus(4403, "forbidden");
    static final CloseStatus AUTH_TIMEOUT = new CloseStatus(4408, "auth-timeout");

    private static final Logger log = LoggerFactory.getLogger(RealTime.class);
    private static final Duration TIME_TO_AUTH = Duration.ofSeconds(5);
    /** The load balancer cuts a connection without traffic after 350 seconds. */
    private static final Duration PING = Duration.ofSeconds(30);
    /** A token of Keycloak with every role is about 2 000. */
    private static final int MAX_FRAME = 16_384;
    private static final long SEND_LIMIT_MS = 5_000;
    private static final Set<String> READERS = Set.of("donor", "recruitment", "logistics", "hospital",
            "administrator", "auditor");
    private static final String DONOR = "donor";

    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    private final Inbox inbox;
    private final JwtDecoder decoder;
    private final JwtAuthenticationConverter roles;
    private final JsonMapper json;
    private final Clock clock;

    RealTime(Inbox inbox, JwtDecoder decoder, JwtAuthenticationConverter roles, JsonMapper json, Clock clock) {
        this.inbox = inbox;
        this.decoder = decoder;
        this.roles = roles;
        this.json = json;
        this.clock = clock;
    }

    private record Ready(String type, Instant expiresAt) {
    }

    private record Unread(String type, long unread) {
    }

    private record News(String type, NotificationPageResponse.Item notification) {
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        if (session instanceof NativeWebSocketSession container
                && container.getNativeSession(Session.class) instanceof Session tomcat) {
            tomcat.getUserProperties().put("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT", SEND_LIMIT_MS);
        }
        connections.put(session.getId(), new Connection(session, clock.instant()));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Connection connection = connections.remove(session.getId());
        if (connection != null) {
            connection.gone();
        }
    }

    /** The parts are joined here, to close with our own code before a frame without end fills the memory. */
    @Override
    public boolean supportsPartialMessages() {
        return true;
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage part) {
        Connection connection = connections.get(session.getId());
        if (connection == null) {
            return;
        }
        connection.arriving.append(part.getPayload());
        if (connection.asked || connection.arriving.length() > MAX_FRAME) {
            close(session.getId(), connection, INVALID_MESSAGE);
        } else if (part.isLast()) {
            connection.asked = true;
            String frame = connection.arriving.toString();
            connection.arriving.setLength(0);
            connection.later(() -> answer(session.getId(), connection, frame));
        }
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
        Connection connection = connections.get(session.getId());
        if (connection != null) {
            close(session.getId(), connection, INVALID_MESSAGE);
        }
    }

    private void answer(String id, Connection connection, String frame) {
        attempt(id, connection, () -> {
            String token = token(frame);
            if (token == null) {
                close(id, connection, INVALID_MESSAGE);
                return;
            }
            Jwt jwt;
            try {
                jwt = decoder.decode(token);
            } catch (JwtException e) {
                close(id, connection, UNAUTHORIZED);
                return;
            }
            if (jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(clock.instant())) {
                close(id, connection, UNAUTHORIZED);
                return;
            }
            AbstractAuthenticationToken user = roles.convert(jwt);
            Reader reader = Readers.of(jwt, user.getAuthorities());
            if (Collections.disjoint(reader.roles(), READERS)) {
                close(id, connection, FORBIDDEN);
                return;
            }
            try {
                connection.audiences = inbox.audiences(reader);
            } catch (RefusedException e) {
                close(id, connection, FORBIDDEN);
                return;
            }
            connection.expiresAt = jwt.getExpiresAt();
            connection.send(text(new Ready("ready", jwt.getExpiresAt())));
            // From here on it hears of the changes: one that comes now waits its turn after the number.
            connection.reader = reader;
            sendUnread(connection);
        });
    }

    /** @return null when the frame is not a valid {@code auth} */
    private String token(String frame) {
        try {
            JsonNode auth = json.readTree(frame);
            JsonNode token = auth.path("token");
            boolean valid = "auth".equals(auth.path("type").asString("")) && token.isString()
                    && !token.asString().isBlank();
            return valid ? token.asString() : null;
        } catch (JacksonException e) {
            return null;
        }
    }

    @Override
    public void changed(InboxChange change) {
        connections.forEach((id, connection) -> {
            if (concerns(change, connection)) {
                connection.later(() -> attempt(id, connection, () -> tell(connection, change)));
            }
        });
    }

    private static boolean concerns(InboxChange change, Connection connection) {
        Reader reader = connection.reader;
        if (reader == null) {
            return false;
        }
        return reader.userId().equals(change.userId()) || !Collections.disjoint(change.audiences(),
                connection.audiences) || notKnownYet(connection);
    }

    /** The registration of a donor can arrive after they connected. */
    private static boolean notKnownYet(Connection connection) {
        return connection.audiences.isEmpty() && connection.reader.roles().contains(DONOR);
    }

    private void tell(Connection connection, InboxChange change) throws IOException {
        if (notKnownYet(connection)) {
            connection.audiences = inbox.audiences(connection.reader);
        }
        if (change.message() != null) {
            var entry = inbox.find(connection.reader.userId(), connection.audiences, change.message());
            if (entry.isEmpty()) {
                return;
            }
            connection.send(text(new News("notification", NotificationPageResponse.Item.from(entry.get()))));
        }
        sendUnread(connection);
    }

    private void sendUnread(Connection connection) throws IOException {
        connection.send(text(new Unread("unread-count",
                inbox.unread(connection.reader.userId(), connection.audiences))));
    }

    /** Closes who did not say who they are, or whose token expired, and keeps the others alive. */
    @Scheduled(fixedDelayString = "${yawar.notifications.real-time.sweep-interval}",
            initialDelayString = "${yawar.notifications.real-time.sweep-interval}")
    public void sweep() {
        Instant now = clock.instant();
        connections.forEach((id, connection) -> {
            Instant expiresAt = connection.expiresAt;
            if (expiresAt == null && !connection.openedAt().plus(TIME_TO_AUTH).isAfter(now)) {
                close(id, connection, AUTH_TIMEOUT);
            } else if (expiresAt != null && !expiresAt.isAfter(now)) {
                close(id, connection, UNAUTHORIZED);
            } else if (!connection.pingedAt.plus(PING).isAfter(now)) {
                connection.pingedAt = now;
                connection.later(() -> attempt(id, connection, () -> connection.send(new PingMessage())));
            }
        });
    }

    private void close(String id, Connection connection, CloseStatus status) {
        connections.remove(id);
        connection.close(status);
    }

    @FunctionalInterface
    private interface Work {
        void run() throws IOException;
    }

    private void attempt(String id, Connection connection, Work work) {
        try {
            work.run();
        } catch (IOException e) {
            // The client went away or does not read: it connects again and reads the inbox.
            close(id, connection, CloseStatus.SESSION_NOT_RELIABLE);
        } catch (RuntimeException e) {
            log.error("A connection was closed: {}", e.getClass().getSimpleName());
            close(id, connection, CloseStatus.SERVER_ERROR);
        }
    }

    private TextMessage text(Object frame) {
        return new TextMessage(json.writeValueAsString(frame));
    }
}
