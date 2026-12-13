package ec.yawar.coldchain.domain;

/**
 * The blood component a fridge keeps, with the range that is the default for it (HU-13: "the default range is the
 * component's and I can adjust it"). The documents name the behaviour but not the numbers; these are the usual storage
 * ranges of the component and can be adjusted per fridge.
 */
public enum Component {
    RED_CELLS(2, 6),
    WHOLE_BLOOD(2, 6),
    PLATELETS(20, 24),
    PLASMA(-40, -18);

    private final TemperatureRange defaultRange;

    Component(double min, double max) {
        this.defaultRange = TemperatureRange.of(min, max);
    }

    public TemperatureRange defaultRange() {
        return defaultRange;
    }
}
