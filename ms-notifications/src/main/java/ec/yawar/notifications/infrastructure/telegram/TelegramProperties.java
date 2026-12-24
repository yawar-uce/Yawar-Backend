package ec.yawar.notifications.infrastructure.telegram;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The bot of this environment. It is not the one of n8n.
 *
 * @param botToken    secret; empty: this environment has no bot
 * @param botName     user name of the bot, without the at sign
 * @param pollTimeout how long Telegram keeps a request open while there is nothing new
 * @param retryDelay  wait after a failure, and between tries to be the replica that reads
 */
@ConfigurationProperties("yawar.notifications.telegram")
record TelegramProperties(@DefaultValue("") String botToken, @DefaultValue("") String botName,
        @DefaultValue("https://api.telegram.org") String apiUrl, @DefaultValue("25s") Duration pollTimeout,
        @DefaultValue("10s") Duration retryDelay) {

    boolean configured() {
        return !botToken.isBlank() && !botName.isBlank();
    }

    /** Without the token. */
    @Override
    public String toString() {
        return "TelegramProperties[" + botName + "]";
    }
}
