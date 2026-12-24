package ec.yawar.notifications.infrastructure.redis;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.notifications.AbstractNotificationsIT;
import ec.yawar.notifications.domain.contact.Channel;
import java.time.Duration;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

class RedisSendRateIT extends AbstractNotificationsIT {

    @Autowired StringRedisTemplate redis;

    @Test
    void allTheReplicasShareTheTurns() {
        redis.delete("notifications:rate:EMAIL");
        RedisSendRate one = new RedisSendRate(redis, 1, 3);
        RedisSendRate other = new RedisSendRate(redis, 1, 3);

        // The bucket refills 3 a second: 40 calls that take a few milliseconds cannot take many more than 3.
        long taken = IntStream.range(0, 40).filter(i -> (i % 2 == 0 ? one : other).take(Channel.EMAIL)).count();

        assertThat(taken).isBetween(3L, 8L);
        redis.delete("notifications:rate:EMAIL");
    }

    @Test
    void withoutRedisTheMessagesGoOut() {
        LettuceConnectionFactory nowhere = new LettuceConnectionFactory("127.0.0.1", 1);
        nowhere.afterPropertiesSet();
        nowhere.start();
        RedisSendRate rate = new RedisSendRate(new StringRedisTemplate(nowhere), 1, 1);

        rate.pause(Channel.EMAIL, Duration.ofMinutes(1));
        assertThat(rate.take(Channel.EMAIL)).isTrue();
        assertThat(rate.take(Channel.EMAIL)).isTrue();
        nowhere.destroy();
    }
}
