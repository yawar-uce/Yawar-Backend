package ec.yawar.coldchain.infrastructure.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The excursion rule ({@code yawar.coldchain.excursion.*}, ADR-049).
 *
 * @param alertAfter  how long, on sensor time, the readings must stay out of range before the excursion opens and the
 *                    alert is raised (RF-29, HU-14: default 0, the first out-of-range reading)
 * @param allowedTime how long an excursion may last before it exceeds the allowed time (RF-30, HU-15: units are
 *                    quarantined); at least {@code alertAfter}
 * @param lateAfter   a transition caused by a reading older than this when it is processed is flagged
 *                    {@code detectedLate}: it is still recorded and published, the flag only lets a consumer word or
 *                    suppress an alert
 * @param lookback    how far before the oldest new reading the evaluation looks to find where a run began (at least
 *                    allowed-time)
 * @param maxSpan     the most the evaluation reads before the newest new reading of a fridge: bounds the cost of a
 *                    reading that arrives very late
 */
@ConfigurationProperties("yawar.coldchain.excursion")
public record ExcursionProperties(Duration alertAfter, Duration allowedTime, Duration lateAfter, Duration lookback,
        Duration maxSpan) {
}
