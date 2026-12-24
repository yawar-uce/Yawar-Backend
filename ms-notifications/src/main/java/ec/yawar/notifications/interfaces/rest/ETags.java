package ec.yawar.notifications.interfaces.rest;

import java.util.OptionalLong;

/** ETag and If-Match of this API: the strong single form {@code "<version>"} and nothing else. */
final class ETags {

    private ETags() {
    }

    static String of(long version) {
        return "\"" + version + "\"";
    }

    /**
     * The version an {@code If-Match} names. {@code *}, weak validators, lists and anything else give empty: the
     * caller answers 412, nothing is guessed from a value it cannot compare.
     *
     * @throws org.springframework.web.ErrorResponseException 428 when the header is missing or blank
     */
    static OptionalLong required(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw ProblemExceptionHandler.ifMatchRequired();
        }
        String value = ifMatch.trim();
        if (value.length() < 3 || value.length() > 21 || value.charAt(0) != '"'
                || value.charAt(value.length() - 1) != '"') {
            return OptionalLong.empty();
        }
        String digits = value.substring(1, value.length() - 1);
        if (!digits.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseLong(digits));
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }
}
