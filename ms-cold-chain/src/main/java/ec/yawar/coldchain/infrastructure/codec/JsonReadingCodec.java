package ec.yawar.coldchain.infrastructure.codec;

import ec.yawar.coldchain.application.InvalidReadingException;
import ec.yawar.coldchain.application.ReadingCodec;
import ec.yawar.coldchain.domain.Reading;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The sensor payload, strictly: a JSON object with exactly {@code ts} (ISO-8601 date-time with offset, a string) and
 * {@code temperature} (a JSON number). Unknown fields, duplicate keys, strings for numbers, missing fields and
 * payloads over {@value #MAX_BYTES} bytes are refused. A refusal says what kind of fault it was, never what the
 * payload held.
 */
@Component
class JsonReadingCodec implements ReadingCodec {

    static final int MAX_BYTES = 512;
    private static final Set<String> FIELDS = Set.of("ts", "temperature");

    private final JsonMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    @Override
    public Reading decode(UUID fridgeId, byte[] payload) {
        if (payload.length == 0 || payload.length > MAX_BYTES) {
            throw malformed("size");
        }
        JsonNode root;
        try {
            root = json.readTree(payload);
        } catch (JacksonException e) {
            // The parser's message quotes the offending text: it is not passed on.
            throw malformed("not JSON");
        }
        if (root == null || !root.isObject() || root.size() != FIELDS.size()
                || !root.propertyNames().containsAll(FIELDS)) {
            throw malformed("fields");
        }
        JsonNode ts = root.get("ts");
        JsonNode temperature = root.get("temperature");
        if (!ts.isString() || !temperature.isNumber()) {
            throw malformed("types");
        }
        try {
            Instant measuredAt = OffsetDateTime.parse(ts.asString()).toInstant();
            return new Reading(fridgeId, measuredAt, temperature.asDouble());
        } catch (DateTimeParseException e) {
            throw malformed("timestamp");
        }
    }

    @Override
    public byte[] encode(Reading reading) {
        // ISO-8601 in UTC with microseconds at most; the number is written by Jackson (shortest round-trip form).
        return ("{\"ts\":\"" + reading.measuredAt() + "\",\"temperature\":" + reading.temperature() + "}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static InvalidReadingException malformed(String what) {
        return new InvalidReadingException(InvalidReadingException.MALFORMED, "Malformed reading payload: " + what);
    }
}
