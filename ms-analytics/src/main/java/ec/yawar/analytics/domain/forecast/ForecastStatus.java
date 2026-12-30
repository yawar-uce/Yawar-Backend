package ec.yawar.analytics.domain.forecast;

/** Whether there is a forecast of the demand. */
public enum ForecastStatus {
    OK,
    /** Too little history: there is no number. */
    INSUFFICIENT_DATA
}
