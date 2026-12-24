package ec.yawar.platform.mongo.autoconfigure;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code yawar.platform.mongo.*}; everything else is read from {@code yawar.platform.*}, as in a PostgreSQL service.
 *
 * @param lease how long a relay keeps the messages it took before another relay may take them; it must be longer
 *              than {@code yawar.platform.outbox.confirm-timeout}
 */
@ConfigurationProperties("yawar.platform.mongo")
public record MongoPlatformProperties(@DefaultValue("30s") Duration lease) {
}
