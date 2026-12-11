package ec.yawar.coldchain.domain;

/**
 * The acceptable temperatures of a fridge, both ends included: a reading outside it is out of range. It must stay
 * inside what a sensor can plausibly report, otherwise an excursion could never be detected.
 *
 * @param min lowest acceptable temperature, degrees Celsius
 * @param max highest acceptable temperature
 */
public record TemperatureRange(double min, double max) {

    public static final double LOWEST = -80;
    public static final double HIGHEST = 60;

    public TemperatureRange {
        if (Double.isNaN(min) || Double.isNaN(max) || Double.isInfinite(min) || Double.isInfinite(max)) {
            throw new InvalidFridgeException("the range must be made of finite numbers");
        }
        if (min >= max) {
            throw new InvalidFridgeException("the minimum must be below the maximum");
        }
        if (min < LOWEST || max > HIGHEST) {
            throw new InvalidFridgeException("the range must stay between " + LOWEST + " and " + HIGHEST + " degrees");
        }
    }

    public static TemperatureRange of(double min, double max) {
        return new TemperatureRange(min, max);
    }

    public boolean contains(double temperature) {
        return temperature >= min && temperature <= max;
    }
}
