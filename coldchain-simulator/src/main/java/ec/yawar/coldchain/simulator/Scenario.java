package ec.yawar.coldchain.simulator;

/** What a simulated sensor does (RF-27, HU-17). The window of the scenario is set by the configuration. */
public enum Scenario {
    /** Stays around the middle of the range with a little noise. */
    NORMAL,
    /** A door left open: the temperature climbs to a peak and comes back, usually without leaving the range. */
    DOOR_OPEN,
    /** Goes above the range for the whole window, then recovers: what an alert must catch. */
    EXCURSION,
    /** Sends nothing during the window: a sensor that lost its signal. */
    SENSOR_SILENCE
}
