package ec.yawar.donors.domain;

import java.util.regex.Pattern;

/** How to reach the donor (RF-09). Everything is optional; the email stays in Keycloak. */
public record Contact(String phone, String telegramUsername, PreferredChannel preferredChannel) {

    /** Digits only, with an optional leading + for the country code. */
    public static final String PHONE_PATTERN = "\\+?[0-9]{7,15}";
    /** The Telegram username rules, with or without the leading @. */
    public static final String TELEGRAM_USERNAME = "@?[A-Za-z][A-Za-z0-9_]{4,31}";

    private static final Pattern PHONE_COMPILED = Pattern.compile(PHONE_PATTERN);
    private static final Pattern TELEGRAM_PATTERN = Pattern.compile(TELEGRAM_USERNAME);

    public Contact {
        if (phone != null && !PHONE_COMPILED.matcher(phone).matches()) {
            throw new IllegalArgumentException("not a phone number");
        }
        if (telegramUsername != null) {
            if (!TELEGRAM_PATTERN.matcher(telegramUsername).matches()) {
                throw new IllegalArgumentException("not a Telegram username");
            }
            // Stored without the @, so one user is written one way.
            telegramUsername = telegramUsername.startsWith("@") ? telegramUsername.substring(1) : telegramUsername;
        }
    }

    public static Contact none() {
        return new Contact(null, null, null);
    }

    /** Personal data never reaches a log. */
    @Override
    public String toString() {
        return "Contact[…]";
    }
}
