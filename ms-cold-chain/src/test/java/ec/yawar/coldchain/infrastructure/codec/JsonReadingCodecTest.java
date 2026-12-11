package ec.yawar.coldchain.infrastructure.codec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.coldchain.application.InvalidReadingException;
import ec.yawar.coldchain.domain.Reading;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JsonReadingCodecTest {

    private final JsonReadingCodec codec = new JsonReadingCodec();
    private final UUID fridge = UUID.randomUUID();

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void decodesTheDocumentedPayload() {
        Reading r = codec.decode(fridge, bytes("{\"ts\":\"2026-12-11T10:00:00Z\",\"temperature\":4.25}"));

        assertThat(r).isEqualTo(new Reading(fridge, Instant.parse("2026-12-11T10:00:00Z"), 4.25));
    }

    @Test
    void acceptsAnOffsetAndAnIntegerTemperature() {
        Reading r = codec.decode(fridge, bytes("{\"temperature\":-18,\"ts\":\"2026-12-11T05:00:00-05:00\"}"));

        assertThat(r.measuredAt()).isEqualTo(Instant.parse("2026-12-11T10:00:00Z"));
        assertThat(r.temperature()).isEqualTo(-18.0);
    }

    @Test
    void encodeAndDecodeAreInverse() {
        Reading original = new Reading(fridge, Instant.parse("2026-12-11T10:00:00.123456Z"), -3.7);

        assertThat(codec.decode(fridge, codec.encode(original))).isEqualTo(original);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "not json at all, secret-looking-text",
            "[]",
            "null",
            "\"ts\"",
            "{}",
            "{\"ts\":\"2026-12-11T10:00:00Z\"}",
            "{\"temperature\":4.0}",
            "{\"ts\":\"2026-12-11T10:00:00Z\",\"temperature\":\"4.0\"}",
            "{\"ts\":1765447200,\"temperature\":4.0}",
            "{\"ts\":\"yesterday\",\"temperature\":4.0}",
            "{\"ts\":\"2026-12-11T10:00:00\",\"temperature\":4.0}",
            "{\"ts\":\"2026-12-11T10:00:00Z\",\"temperature\":4.0,\"extra\":1}",
            "{\"ts\":\"2026-12-11T10:00:00Z\",\"temperature\":4.0,\"temperature\":9.0}",
            "{\"ts\":\"2026-12-11T10:00:00Z\",\"temperature\":null}",
            "{\"ts\":\"2026-12-11T10:00:00Z\",\"temperature\":4.0"})
    void refusesAnythingElseWithoutRepeatingThePayload(String payload) {
        assertThatThrownBy(() -> codec.decode(fridge, bytes(payload)))
                .isInstanceOf(InvalidReadingException.class)
                .satisfies(e -> {
                    assertThat(((InvalidReadingException) e).code()).isEqualTo(InvalidReadingException.MALFORMED);
                    if (payload.length() > 3) {
                        assertThat(e.getMessage()).doesNotContain(payload).doesNotContain("secret");
                    }
                });
    }

    @Test
    void refusesAnOversizedPayload() {
        byte[] huge = new byte[JsonReadingCodec.MAX_BYTES + 1];
        java.util.Arrays.fill(huge, (byte) ' ');

        assertThatThrownBy(() -> codec.decode(fridge, huge)).isInstanceOf(InvalidReadingException.class);
    }
}
