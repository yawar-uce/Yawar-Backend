package ec.yawar.distribution.domain;

import java.util.Optional;
import java.util.stream.Stream;

/**
 * Why ms-inventory refused a command: the {@code code} of {@code inventory.command.rejected}, as its README lists them
 * ("Rejection codes"). What to do about each one is in {@link DistributionRequest#commandRefused}.
 */
public enum RejectionCode {
    RELEASED_BEFORE_RESERVED("released-before-reserved", StatusReason.RELEASED_BEFORE_RESERVED),
    UNIT_EXPIRED("unit-expired", StatusReason.UNIT_NOT_ELIGIBLE),
    INVALID_UNIT_TRANSITION("invalid-unit-transition", StatusReason.UNIT_NOT_ELIGIBLE),
    RESERVATION_NOT_FOUND("reservation-not-found", StatusReason.RESERVATION_NOT_FOUND),
    INVALID_RESERVATION_STATE("invalid-reservation-state", StatusReason.INVALID_RESERVATION_STATE);

    private final String code;
    private final StatusReason reason;

    RejectionCode(String code, StatusReason reason) {
        this.code = code;
        this.reason = reason;
    }

    public StatusReason reason() {
        return reason;
    }

    /** Empty for a code that is not in the table. */
    public static Optional<RejectionCode> of(String code) {
        return Stream.of(values()).filter(known -> known.code.equals(code)).findFirst();
    }
}
