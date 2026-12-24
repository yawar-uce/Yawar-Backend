package ec.yawar.notifications.infrastructure.redis;

import ec.yawar.notifications.application.delivery.SendRate;
import ec.yawar.notifications.domain.contact.Channel;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * A token bucket for each channel in Redis, with the clock of Redis, so that all the replicas together keep the rate.
 * Without Redis the messages go out without it: the other side still answers 429, and that is respected.
 */
@Component
class RedisSendRate implements SendRate {

    private static final Logger log = LoggerFactory.getLogger(RedisSendRate.class);
    /** KEYS: pause, bucket. ARGV: turns a second, which is also the size of the bucket. */
    private static final RedisScript<Long> TAKE = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
            local rate = tonumber(ARGV[1])
            local time = redis.call('TIME')
            local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
            local bucket = redis.call('HMGET', KEYS[2], 'turns', 'at')
            local turns = tonumber(bucket[1]) or rate
            local at = tonumber(bucket[2]) or now
            turns = math.min(rate, turns + math.max(0, now - at) * rate / 1000)
            local taken = 0
            if turns >= 1 then
              turns = turns - 1
              taken = 1
            end
            redis.call('HSET', KEYS[2], 'turns', tostring(turns), 'at', now)
            redis.call('PEXPIRE', KEYS[2], 10000)
            return taken
            """, Long.class);

    private final StringRedisTemplate redis;
    private final Map<Channel, Integer> perSecond;

    RedisSendRate(StringRedisTemplate redis,
            @Value("${yawar.notifications.sending.telegram-per-second}") int telegram,
            @Value("${yawar.notifications.sending.email-per-second}") int email) {
        this.redis = redis;
        this.perSecond = Map.of(Channel.TELEGRAM, telegram, Channel.EMAIL, email);
    }

    @Override
    public boolean take(Channel channel) {
        try {
            Long taken = redis.execute(TAKE, List.of(pauseKey(channel), "notifications:rate:" + channel),
                    perSecond.get(channel).toString());
            return taken == null || taken == 1;
        } catch (DataAccessException e) {
            log.warn("Redis is not available: messages go out without a common rate");
            return true;
        }
    }

    @Override
    public void pause(Channel channel, Duration time) {
        try {
            redis.opsForValue().set(pauseKey(channel), "1", time);
        } catch (DataAccessException e) {
            log.warn("Redis is not available: the channel {} was not paused", channel);
        }
    }

    private static String pauseKey(Channel channel) {
        return "notifications:pause:" + channel;
    }
}
