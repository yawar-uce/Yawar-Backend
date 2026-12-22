package ec.yawar.distribution.application;

/** A hospital user cannot act: the token does not name its hospital in a usable form, or the body names another. */
public class HospitalSiteException extends RuntimeException {

    public enum Cause {
        MISSING("hospital-site-missing"), INVALID("hospital-site-invalid"),
        NOT_ALLOWED("hospital-not-allowed");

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
