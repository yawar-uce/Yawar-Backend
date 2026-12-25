package ec.yawar.analytics.interfaces.rest;

import ec.yawar.analytics.domain.indicators.Dataset;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Reads the query parameters of one request as the contract describes them and remembers the names of those that
 * cannot be read, so that the answer names them all at once.
 */
final class Parameters {

    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern DATE_TEXT = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private final Set<String> invalid = new TreeSet<>();

    /** A local date {@code YYYY-MM-DD}; null when the parameter was not sent. */
    LocalDate date(String name, String value) {
        if (value == null) {
            return null;
        }
        if (DATE_TEXT.matcher(value).matches()) {
            try {
                return LocalDate.parse(value);
            } catch (DateTimeParseException notADate) {
                // 2090-02-30: named below.
            }
        }
        invalid.add(name);
        return null;
    }

    /** A UUID; null when the parameter was not sent. */
    UUID uuid(String name, String value) {
        if (value == null) {
            return null;
        }
        if (UUID_TEXT.matcher(value).matches()) {
            return UUID.fromString(value);
        }
        invalid.add(name);
        return null;
    }

    /** REAL when the parameter was not sent. */
    Dataset dataset(String value) {
        if (value == null || value.equals(Dataset.REAL.name())) {
            return Dataset.REAL;
        }
        if (value.equals(Dataset.DEMO.name())) {
            return Dataset.DEMO;
        }
        invalid.add("dataset");
        return Dataset.REAL;
    }

    /** @throws InvalidParameterException when some parameter could not be read */
    void check() {
        if (!invalid.isEmpty()) {
            throw new InvalidParameterException(invalid.stream().toList());
        }
    }
}
