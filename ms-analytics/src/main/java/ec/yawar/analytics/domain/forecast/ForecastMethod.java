package ec.yawar.analytics.domain.forecast;

/** How a forecast was computed. */
public enum ForecastMethod {
    /** The baseline: the mean of the last weeks. */
    MOVING_AVERAGE,
    /** Level and trend. */
    HOLT,
    /** Level, trend and the season of the year. */
    HOLT_WINTERS
}
