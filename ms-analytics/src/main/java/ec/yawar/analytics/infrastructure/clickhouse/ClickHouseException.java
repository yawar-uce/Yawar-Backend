package ec.yawar.analytics.infrastructure.clickhouse;

/** ClickHouse did not do what it was asked. Never an empty answer in its place. */
public abstract class ClickHouseException extends RuntimeException {

    protected ClickHouseException(String message, Throwable cause) {
        super(message, cause);
    }
}
