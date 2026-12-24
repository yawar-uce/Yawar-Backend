package ec.yawar.notifications.infrastructure.redis;

import ec.yawar.notifications.application.telegram.LinkAttempts;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Wrong codes of each chat in one hour, in Redis so that they expire on their own. The key has no chat id. Without Redis
 * nobody is stopped: a code has 256 random bits and lives 10 minutes, so this limit only saves work.
 */
@Component
class RedisLinkAttempts implements LinkAttempts {

    private static final Logger log = LoggerFactory.getLogger(RedisLinkAttempts.class);
    private static final int LIMIT = 5;
    private static final Duration WINDOW = Duration.ofHours(1);

    private final StringRedisTemplate redis;

    RedisLinkAttempts(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public boolean tooMany(String chatId) {
        try {
            String count = redis.opsForValue().get(key(chatId));
            return count != null && Integer.parseInt(count) >= LIMIT;
        } catch (DataAccessException e) {
            log.warn("Redis is not available: the wrong codes of a chat are not counted");
            return false;
        }
    }

    @Override
    public void failed(String chatId) {
        try {
            Long count = redis.opsForValue().increment(key(chatId));
            if (count != null && count == 1) {
                redis.expire(key(chatId), WINDOW);
            }
        } catch (DataAccessException e) {
            log.warn("Redis is not available: a wrong code was not counted");
        }
    }

    private static String key(String chatId) {
        return "notifications:link-attempts:" + UUID.nameUUIDFromBytes(chatId.getBytes(StandardCharsets.UTF_8));
    }
}
