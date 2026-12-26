package ec.yawar.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The API Gateway waits 2 s for an answer and then says 504 itself (YAW-DOC-07 §9.4). When ClickHouse is down this
 * service must give its own 503 {@code analytics-unavailable} before that, so the longest wait for a connection has
 * to fit well inside those 2 s. Found with the whole stack: the wait was 2 s and the caller got a 504.
 */
class GatewayBudgetTest {

    private static final Duration GATEWAY_WAITS = Duration.ofSeconds(2);

    @Test
    void theWaitForAConnectionToClickHouse_endsWellBeforeTheGatewayGivesUp() throws IOException {
        String settings;
        try (InputStream file = getClass().getResourceAsStream("/application.yml")) {
            settings = new String(file.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher setting = Pattern.compile("clickhouse:[\\s\\S]*?\\n\\s+connect-timeout:\\s*(\\d+)(ms|s)\\b").matcher(settings);

        assertThat(setting.find()).as("the settings of ClickHouse give connect-timeout").isTrue();
        long amount = Long.parseLong(setting.group(1));
        Duration wait = "s".equals(setting.group(2)) ? Duration.ofSeconds(amount) : Duration.ofMillis(amount);
        assertThat(wait).as("the wait for a connection to ClickHouse").isLessThanOrEqualTo(GATEWAY_WAITS.dividedBy(2));
    }
}
