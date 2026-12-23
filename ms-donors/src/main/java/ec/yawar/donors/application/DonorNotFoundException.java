package ec.yawar.donors.application;

/** The account has no donor profile yet: it is created by the first {@code GET /donors/me}. */
public class DonorNotFoundException extends RuntimeException {
}
