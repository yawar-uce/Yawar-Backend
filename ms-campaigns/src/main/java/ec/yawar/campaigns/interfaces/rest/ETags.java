package ec.yawar.campaigns.interfaces.rest;

/** The ETag of this API: the strong single form {@code "<version>"} and nothing else. */
final class ETags {

    private ETags() {
    }

    static String of(long version) {
        return "\"" + version + "\"";
    }
}
