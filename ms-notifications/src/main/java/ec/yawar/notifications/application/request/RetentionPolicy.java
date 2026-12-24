package ec.yawar.notifications.application.request;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Red: checks nothing. */
@Component
public class RetentionPolicy {

    RetentionPolicy(@Value("${yawar.notifications.lookback.retention-enabled:false}") boolean enabled,
            @Value("${yawar.notifications.lookback.retention-period:}") String period) {
    }
}
