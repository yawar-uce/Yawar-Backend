package ec.yawar.notifications.application.request;

import java.time.Period;
import java.time.format.DateTimeParseException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Whether the contact of a deleted account is kept for the requests of the blood bank, and for how long. Off by default.
 * The period has no default value: the law has to give it, not the code (ADR-056).
 */
@Component
public class RetentionPolicy {

    private final Period period;

    RetentionPolicy(@Value("${yawar.notifications.lookback.retention-enabled}") boolean enabled,
            @Value("${yawar.notifications.lookback.retention-period}") String period) {
        this.period = enabled ? parse(period) : null;
    }

    private static Period parse(String text) {
        try {
            Period period = Period.parse(text);
            if (!period.isZero() && !period.isNegative()) {
                return period;
            }
        } catch (DateTimeParseException e) {
            // Told below, with the name of the property.
        }
        throw new IllegalStateException("yawar.notifications.lookback.retention-period must be a positive period such as "
                + "P30D when retention-enabled is true");
    }

    public boolean enabled() {
        return period != null;
    }

    Period period() {
        return period;
    }
}
