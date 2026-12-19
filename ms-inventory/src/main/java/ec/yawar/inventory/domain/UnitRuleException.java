package ec.yawar.inventory.domain;

/** A business rule of the unit refused the change, although the transition itself exists. Nothing changed. */
public class UnitRuleException extends RuntimeException {

    public enum Rule {
        /** A unit becomes AVAILABLE only with a confirmed blood type. */
        BLOOD_TYPE_REQUIRED("blood-type-required"),
        /** An expired unit is never released, reserved or dispatched (RN-06). */
        UNIT_EXPIRED("unit-expired"),
        /** A discard needs a reason a person may give (HU-20). */
        DISCARD_REASON_REQUIRED("discard-reason-required"),
        /** Staff move a unit only to QUARANTINE or DISCARDED; the other states belong to release and to the saga. */
        STATE_NOT_SETTABLE("state-not-settable");

        private final String code;

        Rule(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private final Rule rule;

    public UnitRuleException(Rule rule) {
        super(rule.code());
        this.rule = rule;
    }

    public Rule rule() {
        return rule;
    }

    public String code() {
        return rule.code();
    }
}
