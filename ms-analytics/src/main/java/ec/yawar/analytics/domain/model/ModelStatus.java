package ec.yawar.analytics.domain.model;

/** What became of a model version. */
public enum ModelStatus {
    /** The one the forecasts use. */
    CURRENT,
    /** It was the current one. */
    REPLACED,
    /** It was not better than the current one over the same weeks. */
    REJECTED
}
