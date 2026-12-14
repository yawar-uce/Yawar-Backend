package ec.yawar.coldchain.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RawReadingTest {

    private static final UUID FRIDGE = UUID.fromString("7b0c8a52-3f0e-4a57-9d55-2f6f0f1f3a01");

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void readingsWithTheSameFridgeAndPayloadBytesAreEqual() {
        RawReading first = new RawReading(FRIDGE, bytes("{\"t\":4.1}"));
        RawReading second = new RawReading(FRIDGE, bytes("{\"t\":4.1}"));

        assertThat(first).isEqualTo(second).hasSameHashCodeAs(second);
        assertThat(Set.of(first)).contains(second);
    }

    @Test
    void aDifferentPayloadOrFridgeIsADifferentReading() {
        RawReading reading = new RawReading(FRIDGE, bytes("{\"t\":4.1}"));

        assertThat(reading).isNotEqualTo(new RawReading(FRIDGE, bytes("{\"t\":4.2}")));
        assertThat(reading).isNotEqualTo(new RawReading(UUID.randomUUID(), bytes("{\"t\":4.1}")));
        assertThat(reading).isNotEqualTo(null).isNotEqualTo("a text");
    }

    @Test
    void toStringShowsTheFridgeAndTheSizeOfThePayload() {
        assertThat(new RawReading(FRIDGE, bytes("12345")))
                .hasToString("RawReading[fridgeId=" + FRIDGE + ", payload=5 bytes]");
    }

    @Test
    void fridgeAndPayloadAreRequired() {
        assertThatNullPointerException().isThrownBy(() -> new RawReading(null, bytes("x"))).withMessage("fridgeId");
        assertThatNullPointerException().isThrownBy(() -> new RawReading(FRIDGE, null)).withMessage("payload");
    }
}
