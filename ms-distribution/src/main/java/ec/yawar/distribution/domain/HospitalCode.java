package ec.yawar.distribution.domain;

import java.util.regex.Pattern;

/**
 * The hospital of a user, as the claim {@code site} of the token names it, e.g. {@code quito-hcam}. Text, not an id of
 * another service. It is never corrected: a value in another form is refused, so two spellings cannot split a hospital.
 */
public record HospitalCode(String value) {

    public static final int MAX_LENGTH = 64;
    private static final Pattern FORMAT = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");

    public HospitalCode {
        if (value == null || value.length() > MAX_LENGTH || !FORMAT.matcher(value).matches()) {
            throw new IllegalArgumentException("a hospital code is lowercase letters, digits and single hyphens");
        }
    }
}
