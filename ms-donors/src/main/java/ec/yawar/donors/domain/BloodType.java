package ec.yawar.donors.domain;

import java.util.Arrays;

/** ABO/Rh blood type. Health data (LOPDP special category): never in events or logs, encrypted at rest (RNF-02). */
public enum BloodType {
    O_NEGATIVE("O-"),
    O_POSITIVE("O+"),
    A_NEGATIVE("A-"),
    A_POSITIVE("A+"),
    B_NEGATIVE("B-"),
    B_POSITIVE("B+"),
    AB_NEGATIVE("AB-"),
    AB_POSITIVE("AB+");

    private final String label;

    BloodType(String label) {
        this.label = label;
    }

    /** The usual notation, e.g. {@code AB-}. */
    public String label() {
        return label;
    }

    public static BloodType fromLabel(String label) {
        return Arrays.stream(values()).filter(t -> t.label.equals(label)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown blood type"));
    }
}
