package ec.yawar.donors.domain;

/** A field that changed, with the value it had; null when it was empty (RNF-03). */
public record ProfileChange(String field, String previousValue) {

    /** The previous value is personal or health data. */
    @Override
    public String toString() {
        return "ProfileChange[field=" + field + "]";
    }
}
