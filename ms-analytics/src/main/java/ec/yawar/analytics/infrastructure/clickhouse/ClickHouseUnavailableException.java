package ec.yawar.analytics.infrastructure.clickhouse;

/**
 * ClickHouse did not answer, refused the account or is too busy: trying again later can work. The message never
 * carries the password.
 */
public class ClickHouseUnavailableException extends ClickHouseException {

    public ClickHouseUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
