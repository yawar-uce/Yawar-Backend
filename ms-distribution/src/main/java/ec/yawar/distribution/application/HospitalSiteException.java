package ec.yawar.distribution.application;

/** The caller has the role hospital, but the token does not say which hospital in a form that can be used. */
public class HospitalSiteException extends RuntimeException {

    public enum Cause {
        MISSING("hospital-site-missing"), INVALID("hospital-site-invalid");

        private final String code;

        Cause(String code) {
            this.code = code;
        }
    }

    private final Cause reason;

    public HospitalSiteException(Cause reason) {
        super(reason.code);
        this.reason = reason;
    }

    public Cause reason() {
        return reason;
    }

    public String code() {
        return reason.code;
    }
}
