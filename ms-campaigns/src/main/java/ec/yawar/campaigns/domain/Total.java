package ec.yawar.campaigns.domain;

/**
 * A number of people, as it is shown outside this service.
 *
 * @param value  the number; null when it is not given
 * @param masked true when the number is not given
 */
public record Total(Integer value, boolean masked) {

    public static Total exact(int value) {
        return new Total(value, false);
    }

    /** For who must not learn a small number. Nothing is hidden yet. */
    public static Total safe(int value) {
        return exact(value);
    }
}
