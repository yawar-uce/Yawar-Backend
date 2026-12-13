package ec.yawar.coldchain.domain;

/**
 * What the dashboard says about a fridge right now (YAW-244). The database derives it from the last reading and the
 * open excursion, so every page and the summary agree:
 * <ul>
 *   <li>{@code EXCURSION}: an excursion is open, or the last reading is fresh and outside the range. An open excursion
 *       wins over silence: a sensor that stops while the fridge is out of range stays an excursion (nothing closes it,
 *       ADR-049), it is never reported as "no data".</li>
 *   <li>{@code NO_DATA}: no excursion is open and there is no reading, or the last one is older than the staleness
 *       limit (the sensor is silent, RF-31), so nothing can be said about the temperature.</li>
 *   <li>{@code IN_RANGE}: a fresh last reading inside the range; the limits themselves are in range.</li>
 * </ul>
 */
public enum FridgeStatus {
    IN_RANGE, EXCURSION, NO_DATA
}
