package ec.yawar.inventory.domain;

/** ABO group and Rh factor of a unit. The type of a unit is a property of the product, confirmed by staff at release. */
public enum BloodType {
    O_NEG(Abo.O, Rh.NEGATIVE),
    O_POS(Abo.O, Rh.POSITIVE),
    A_NEG(Abo.A, Rh.NEGATIVE),
    A_POS(Abo.A, Rh.POSITIVE),
    B_NEG(Abo.B, Rh.NEGATIVE),
    B_POS(Abo.B, Rh.POSITIVE),
    AB_NEG(Abo.AB, Rh.NEGATIVE),
    AB_POS(Abo.AB, Rh.POSITIVE);

    public enum Abo { O, A, B, AB }

    public enum Rh { POSITIVE, NEGATIVE }

    private final Abo abo;
    private final Rh rh;

    BloodType(Abo abo, Rh rh) {
        this.abo = abo;
        this.rh = rh;
    }

    public Abo abo() {
        return abo;
    }

    public Rh rh() {
        return rh;
    }
}
