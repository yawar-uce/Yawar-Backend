package ec.yawar.notifications.infrastructure.redis;

import ec.yawar.notifications.application.inbox.InboxChange;
import ec.yawar.notifications.application.inbox.InboxWatcher;
import ec.yawar.notifications.domain.message.Audience;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tells every replica, this one too, what changed in the inboxes, once it is committed. Without Redis only the
 * connections of this replica hear of it; the others see it when they read the inbox again.
 */
@Configuration(proxyBeanMethods = false)
class RedisInboxChanges {

    private static final Logger log = LoggerFactory.getLogger(RedisInboxChanges.class);
    private static final String CHANNEL = "notifications:changes";

    private final StringRedisTemplate redis;
    private final InboxWatcher watcher;
    private final JsonMapper json;

    RedisInboxChanges(StringRedisTemplate redis, InboxWatcher watcher, JsonMapper json) {
        this.redis = redis;
        this.watcher = watcher;
        this.json = json;
    }

    private record Told(UUID message, List<String> audiences, String userId) {
    }

    @TransactionalEventListener
    void tell(InboxChange change) {
        try {
            redis.convertAndSend(CHANNEL, json.writeValueAsString(new Told(change.message(),
                    change.audiences().stream().map(Audience::key).toList(), change.userId())));
        } catch (DataAccessException e) {
            log.warn("Redis is not available: only this replica hears of the change");
            watcher.changed(change);
        }
    }

    @Bean
    RedisMessageListenerContainer inboxChanges(RedisConnectionFactory connections) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connections);
        container.addMessageListener((message, pattern) -> {
            Told told = json.readValue(new String(message.getBody(), StandardCharsets.UTF_8), Told.class);
            watcher.changed(new InboxChange(told.message(), told.audiences().stream().map(Audience::new).toList(),
                    told.userId()));
        }, new ChannelTopic(CHANNEL));
        // The service starts without Redis and subscribes when it is back.
        container.setRecoveryInterval(5_000);
        return container;
    }
}
