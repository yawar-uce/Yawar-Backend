package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The API Gateway waits 2 s for an answer and then says 504 itself (YAW-DOC-07 §9.4). When MongoDB is down this
 * service must give its own 503 {@code campaigns-unavailable} before that, so the longest wait for a MongoDB server
 * has to fit well inside those 2 s. Found with the whole stack: the wait was 5 s and the caller got a 504.
 */
class GatewayBudgetTest {

    private static final long GATEWAY_WAITS_MS = 2000;

    @Test
    void theWaitForAMongoDbServer_endsWellBeforeTheGatewayGivesUp() throws IOException {
        String settings;
        try (InputStream file = getClass().getResourceAsStream("/application.yml")) {
            settings = new String(file.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher option = Pattern.compile("serverSelectionTimeoutMS=(\\d+)").matcher(settings);

        assertThat(option.find()).as("the connection string sets serverSelectionTimeoutMS").isTrue();
        assertThat(Long.parseLong(option.group(1))).as("the wait for a MongoDB server, in ms")
                .isLessThanOrEqualTo(GATEWAY_WAITS_MS / 2);
    }
}
