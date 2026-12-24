package ec.yawar.notifications.infrastructure.redis;

import ec.yawar.notifications.application.delivery.SendRate;
import ec.yawar.notifications.domain.contact.Channel;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Red: it does not count yet. */
@Component
class RedisSendRate implements SendRate {

    RedisSendRate(StringRedisTemplate redis, @Value("${none:1}") int telegram, @Value("${none:1}") int email) {
    }

    @Override
    public boolean take(Channel channel) {
        return false;
    }

    @Override
    public void pause(Channel channel, Duration time) {
    }
}
