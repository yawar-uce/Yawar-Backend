package ec.yawar.coldchain.domain;

/** Why a reading is refused. The code is the metric tag and the log text: it never contains the reading itself. */
public enum ReadingRejection {
    NOT_A_NUMBER,
    TEMPERATURE_OUT_OF_RANGE,
    TIMESTAMP_IN_FUTURE,
    TIMESTAMP_TOO_OLD
}
