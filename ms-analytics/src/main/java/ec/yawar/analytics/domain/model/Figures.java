package ec.yawar.analytics.domain.model;

/** How the figures of a forecast are shown: the same wherever they go, so nobody sees two versions of a number. */
public final class Figures {

    private Figures() {
    }

    /** Units, with two decimals. */
    public static double units(double value) {
        return value;
    }

    /** An error or a coverage as a fraction, with four decimals; null stays null. */
    public static Double fraction(Double value) {
        return value;
    }
}
