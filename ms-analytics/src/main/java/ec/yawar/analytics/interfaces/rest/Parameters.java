package ec.yawar.analytics.interfaces.rest;

import ec.yawar.analytics.domain.indicators.Dataset;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Reads the query parameters of one request as the contract describes them and remembers the names of those that
 * cannot be read, so that the answer names them all at once.
 */
final class Parameters {

    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern DATE_TEXT = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    /** At most six digits: enough for every limit of the contract, and it always fits an int. */
    private static final Pattern DIGITS = Pattern.compile("[0-9]{1,6}");

    private final Set<String> invalid = new TreeSet<>();

    /** The value as it came; a parameter that was not sent is named among those that cannot be read. */
    String required(String name, String value) {
        if (value == null) {
            invalid.add(name);
        }
        return value;
    }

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

    /** One of the values the contract lists; null when the parameter was not sent. */
    String oneOf(String name, String value, List<String> allowed) {
        if (value == null || allowed.contains(value)) {
            return value;
        }
        invalid.add(name);
        return null;
    }

    /** A whole number between two limits, both included; the default when the parameter was not sent. */
    int integer(String name, String value, int minimum, int maximum, int byDefault) {
        if (value == null) {
            return byDefault;
        }
        if (DIGITS.matcher(value).matches()) {
            int number = Integer.parseInt(value);
            if (number >= minimum && number <= maximum) {
                return number;
            }
        }
        invalid.add(name);
        return byDefault;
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

    /** The dataset in a member of a JSON body; REAL when the member is not there. Anything but an object has no members. */
    Dataset dataset(JsonNode body, String member) {
        if (!body.isObject()) {
            invalid.add(member);
            return Dataset.REAL;
        }
        JsonNode value = body.get(member);
        if (value == null) {
            return Dataset.REAL;
        }
        // A null, a number or a list is not a dataset: a text that is none either.
        return dataset(value.isString() ? value.asString() : "");
    }

    /** @throws InvalidParameterException when some parameter could not be read */
    void check() {
        if (!invalid.isEmpty()) {
            throw new InvalidParameterException(invalid.stream().toList());
        }
    }
}
