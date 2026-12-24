package ec.yawar.notifications.infrastructure.telegram;

import ec.yawar.notifications.application.telegram.TelegramLinks;
import ec.yawar.notifications.infrastructure.scheduling.AdvisoryLock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reads what donors write to the bot with long polling, so Telegram needs no public address of Yawar. Telegram gives each
 * message to one reader only: the replica that holds the advisory lock. It is given back now and then, so that a
 * replica whose connection to the database broke does not go on reading next to another one.
 */
@Component
class TelegramPoller implements SmartLifecycle {

    static final String LOCK = "notifications.telegram";
    private static final Logger log = LoggerFactory.getLogger(TelegramPoller.class);
    private static final Duration TURN = Duration.ofMinutes(5);
    private static final String START = "/start ";
    private static final String LINKED = "Listo. Desde ahora te enviaremos por aquí los avisos de tus citas. "
            + "Puedes cambiarlo cuando quieras en tus preferencias.";
    /** The same for a code that was used, expired, replaced or never existed. */
    private static final String NOT_LINKED = "Ese enlace no es válido o ya venció. Pide uno nuevo en tus preferencias.";

    private final TelegramApi telegram;
    private final TelegramProperties properties;
    private final TelegramLinks links;
    private final AdvisoryLock lock;
    private final JdbcClient jdbc;
    private volatile Thread reader;

    TelegramPoller(TelegramApi telegram, TelegramProperties properties, TelegramLinks links, AdvisoryLock lock,
            JdbcClient jdbc) {
        this.telegram = telegram;
        this.properties = properties;
        this.links = links;
        this.lock = lock;
        this.jdbc = jdbc;
    }

    @Override
    public void start() {
        if (!properties.configured()) {
            log.info("No Telegram bot is configured: only email is offered");
            return;
        }
        // Known before it runs: the thread stops when it is not the reader.
        Thread next = Thread.ofVirtual().name("telegram-poller").unstarted(this::run);
        reader = next;
        next.start();
    }

    @Override
    public void stop() {
        Thread running = reader;
        reader = null;
        if (running != null) {
            running.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return reader != null;
    }

    private void run() {
        while (isMine()) {
            boolean read = false;
            try {
                read = lock.runExclusively(LOCK, this::readForAWhile).orElse(false);
            } catch (TelegramException e) {
                log.warn("The messages of the bot could not be read: {}", e.kind());
            } catch (RuntimeException e) {
                // Neither the text nor the cause: they could carry a message of a donor.
                log.warn("The messages of the bot could not be handled: {}", e.getClass().getSimpleName());
            }
            if (!read) {
                pause();
            }
        }
    }

    private boolean readForAWhile() {
        long end = System.nanoTime() + TURN.toNanos();
        long next = jdbc.sql("SELECT next_update FROM telegram_offset").query(Long.class).single();
        while (isMine() && System.nanoTime() < end) {
            for (TelegramApi.Update update : telegram.updates(next)) {
                handle(update);
                next = update.id() + 1;
                jdbc.sql("UPDATE telegram_offset SET next_update = :next").param("next", next).update();
            }
        }
        return true;
    }

    private void handle(TelegramApi.Update update) {
        if (!update.text().startsWith(START)) {
            return;
        }
        boolean linked = links.open(update.text().substring(START.length()).strip(), update.chatId());
        try {
            telegram.send(update.chatId(), linked ? LINKED : NOT_LINKED);
        } catch (TelegramException e) {
            log.warn("The answer of the bot was not sent: {}", e.kind());
        }
    }

    private boolean isMine() {
        return Thread.currentThread() == reader && !Thread.currentThread().isInterrupted();
    }

    private void pause() {
        try {
            Thread.sleep(properties.retryDelay());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
