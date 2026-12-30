package ec.yawar.analytics.infrastructure.clickhouse;

/** ClickHouse answered that the statement is wrong: trying it again gives the same answer. */
public class ClickHouseQueryException extends ClickHouseException {

    private final int code;

    public ClickHouseQueryException(int code, String message) {
        super(message, null);
        this.code = code;
    }

    /** The error code of ClickHouse, e.g. 60 for an unknown table. */
    public int code() {
        return code;
    }
}
