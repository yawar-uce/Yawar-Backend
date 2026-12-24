package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.catalina.util.ServerInfo;
import org.junit.jupiter.api.Test;

/**
 * The image scan (V-03) rejects an embedded Tomcat older than 11.0.29, the first one with the fix of
 * CVE-2026-118028 (YAW-367). This test fails first, on the developer machine, when the version goes back.
 */
class EmbeddedTomcatVersionTest {

    private static final int[] FIRST_FIXED = {11, 0, 29};

    @Test
    void embeddedTomcatHasTheFixOfCve2026118028() {
        String number = ServerInfo.getServerNumber();   // "11.0.29.0"
        String[] parts = number.split("\\.");

        assertThat(parts).as("version of the embedded Tomcat: %s", number).hasSizeGreaterThanOrEqualTo(3);
        long found = weight(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        assertThat(found)
                .as("embedded Tomcat %s must be 11.0.29 or later (CVE-2026-118028)", number)
                .isGreaterThanOrEqualTo(weight(FIRST_FIXED[0], FIRST_FIXED[1], FIRST_FIXED[2]));
    }

    private static long weight(int major, int minor, int patch) {
        return major * 1_000_000L + minor * 1_000L + patch;
    }
}
