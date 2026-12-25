package ec.yawar.notifications.infrastructure.redis;

import ec.yawar.notifications.application.contact.StopAttempts;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Requests of each address in each minute of the clock of the service, in Redis so that every replica counts the same
 * and the counts expire on their own. The key has no address. Without Redis nobody is stopped: a code has 256 random
 * bits, so this limit only saves work.
 */
@Component
class RedisStopAttempts implements StopAttempts {

    static final int PER_MINUTE = 10;
    private static final Logger log = LoggerFactory.getLogger(RedisStopAttempts.class);
    private static final long MINUTE = 60;

    private final StringRedisTemplate redis;

    RedisStopAttempts(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Optional<Duration> count(String address, Instant now) {
        long second = now.getEpochSecond();
        String key = "notifications:unsubscribe:" + UUID.nameUUIDFromBytes(address.getBytes(StandardCharsets.UTF_8))
                + ":" + second / MINUTE;
        try {
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1) {
                redis.expire(key, Duration.ofSeconds(2 * MINUTE));
            }
            return count != null && count > PER_MINUTE ? Optional.of(Duration.ofSeconds(MINUTE - second % MINUTE))
                    : Optional.empty();
        } catch (DataAccessException e) {
            log.warn("Redis is not available: the requests to stop the invitations are not counted");
            return Optional.empty();
        }
    }
}
