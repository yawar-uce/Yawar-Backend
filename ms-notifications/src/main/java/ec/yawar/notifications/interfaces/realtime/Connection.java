package ec.yawar.notifications.interfaces.realtime;

import ec.yawar.notifications.application.inbox.Reader;
import ec.yawar.notifications.domain.message.Audience;
import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

/** One open tab. Its work runs in order on a thread of its own, so a slow client only delays itself. */
final class Connection {

    private final WebSocketSession session;
    private final Instant openedAt;
    private final ExecutorService work = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("ws-").factory());
    /** The parts of the frame that is arriving. Only the thread that receives uses it. */
    final StringBuilder arriving = new StringBuilder();

    volatile boolean asked;
    volatile Instant pingedAt;
    /** Null until the token was accepted. */
    volatile Reader reader;
    volatile Set<Audience> audiences = Set.of();
    volatile Instant expiresAt;

    Connection(WebSocketSession session, Instant now) {
        this.session = session;
        this.openedAt = now;
        this.pingedAt = now;
    }

    Instant openedAt() {
        return openedAt;
    }

    void later(Runnable task) {
        try {
            work.execute(task);
        } catch (RejectedExecutionException e) {
            // It is closed.
        }
    }

    void send(WebSocketMessage<?> frame) throws IOException {
        if (session.isOpen()) {
            session.sendMessage(frame);
        }
    }

    void close(CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException e) {
            // The other side had already gone.
        }
        gone();
    }

    void gone() {
        work.shutdown();
    }
}
