package ec.yawar.campaigns.domain;

/**
 * A number of people, as it is shown outside this service.
 *
 * @param value  the number; null when it is not given
 * @param masked true when the number is between 1 and 4 and is not given
 */
public record Total(Integer value, boolean masked) {

    /** From this many people on, a number points at nobody. */
    private static final int FEWEST_SHOWN = 5;

    public static Total exact(int value) {
        return new Total(value, false);
    }

    /**
     * For who must not learn a small number: between 1 and 4 it could point at one person, so it is not given. Zero
     * is nobody and is given.
     */
    public static Total safe(int value) {
        return value > 0 && value < FEWEST_SHOWN ? new Total(null, true) : exact(value);
    }
}
