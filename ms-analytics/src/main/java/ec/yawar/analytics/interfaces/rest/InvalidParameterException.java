package ec.yawar.analytics.interfaces.rest;

import java.util.List;

/** Parameters of the request that cannot be read as what they are. Only their names are kept, never their values. */
class InvalidParameterException extends RuntimeException {

    private final transient List<String> fields;

    InvalidParameterException(List<String> fields) {
        super("invalid parameters: " + fields);
        this.fields = List.copyOf(fields);
    }

    List<String> fields() {
        return fields;
    }
}
