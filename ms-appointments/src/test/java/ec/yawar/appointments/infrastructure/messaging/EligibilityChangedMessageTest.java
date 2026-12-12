package ec.yawar.appointments.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** What the consumer accepts of a donors.eligibility.changed envelope, and what can never succeed. */
class EligibilityChangedMessageTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID DONOR = UUID.fromString("0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10");

    private static Envelope envelope(String eventType, int schemaVersion, String aggregateId, long version,
            String payload) {
        return new Envelope(UUID.randomUUID(), eventType, aggregateId, version, Instant.parse("2090-01-01T00:00:00Z"),
                schemaVersion, "corr-1", null, null, "ms-donors", JSON.readTree(payload));
    }

    private static Envelope valid(String payload) {
        return envelope("donors.eligibility.changed", 1, DONOR.toString(), 4, payload);
    }

    @Test
    void aCompleteEventBecomesTheProjectionRowWithTheEnvelopeVersion() {
        Envelope envelope = valid("{\"donorId\":\"" + DONOR + "\",\"userId\":\"sub-1\",\"eligible\":false,"
                + "\"nextEligibleDate\":\"2090-07-01\",\"profileComplete\":true}");

        Eligibility row = EligibilityChangedMessage.from(envelope).toEligibility();

        assertThat(row.donorId().value()).isEqualTo(DONOR);
        assertThat(row.userId()).isEqualTo("sub-1");
        assertThat(row.eligible()).isFalse();
        assertThat(row.nextEligibleDate()).isEqualTo(LocalDate.of(2090, 7, 1));
        assertThat(row.profileComplete()).isTrue();
        assertThat(row.aggregateVersion()).isEqualTo(4);
    }

    @Test
    void theSubjectAndTheDateAreOptionalAndUnknownFieldsAreIgnored() {
        for (String optional : new String[] {"", ",\"userId\":null,\"nextEligibleDate\":null"}) {
            Envelope envelope = valid("{\"donorId\":\"" + DONOR + "\",\"eligible\":true,\"profileComplete\":false,"
                    + "\"somethingNew\":{\"a\":1}" + optional + "}");

            Eligibility row = EligibilityChangedMessage.from(envelope).toEligibility();

            assertThat(row.userId()).isNull();
            assertThat(row.nextEligibleDate()).isNull();
            assertThat(row.eligible()).isTrue();
            assertThat(row.profileComplete()).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"eligible\":true,\"profileComplete\":true}",
            "{\"donorId\":\"not-a-uuid\",\"eligible\":true,\"profileComplete\":true}",
            "{\"donorId\":42,\"eligible\":true,\"profileComplete\":true}",
            "{\"donorId\":\"0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10\",\"profileComplete\":true}",
            "{\"donorId\":\"0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10\",\"eligible\":\"yes\",\"profileComplete\":true}",
            "{\"donorId\":\"0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10\",\"eligible\":true}",
            "{\"donorId\":\"0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10\",\"eligible\":true,\"profileComplete\":null}",
            "{\"donorId\":\"0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10\",\"eligible\":true,\"profileComplete\":true,"
                    + "\"nextEligibleDate\":\"01/07/2090\"}",
            "{\"donorId\":\"0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10\",\"eligible\":true,\"profileComplete\":true,"
                    + "\"nextEligibleDate\":20900701}",
            "{\"donorId\":\"0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10\",\"eligible\":true,\"profileComplete\":true,"
                    + "\"userId\":\"  \"}",
            "{\"donorId\":\"0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10\",\"eligible\":true,\"profileComplete\":true,"
                    + "\"userId\":7}",
            "[]",
            "\"text\""})
    void aPayloadThatBreaksTheContractCanNeverSucceed(String payload) {
        assertThatThrownBy(() -> EligibilityChangedMessage.from(valid(payload)))
                .isInstanceOf(NonRetryableMessageException.class);
    }

    @Test
    void aWrongEventTypeSchemaVersionOrAggregateIdCanNeverSucceed() {
        String payload = "{\"donorId\":\"" + DONOR + "\",\"eligible\":true,\"profileComplete\":true}";

        assertThatThrownBy(() -> EligibilityChangedMessage.from(
                envelope("donors.donor.registered", 1, DONOR.toString(), 1, payload)))
                .isInstanceOf(NonRetryableMessageException.class);
        assertThatThrownBy(() -> EligibilityChangedMessage.from(
                envelope("donors.eligibility.changed", 2, DONOR.toString(), 1, payload)))
                .isInstanceOf(NonRetryableMessageException.class);
        assertThatThrownBy(() -> EligibilityChangedMessage.from(
                envelope("donors.eligibility.changed", 1, UUID.randomUUID().toString(), 1, payload)))
                .isInstanceOf(NonRetryableMessageException.class);
        assertThatThrownBy(() -> EligibilityChangedMessage.from(
                envelope("donors.eligibility.changed", 1, "D-17", 1, payload)))
                .isInstanceOf(NonRetryableMessageException.class);
    }

    @Test
    void aNegativeAggregateVersionCanNeverSucceed() {
        // The platform Envelope refuses a negative version itself; this checks the guard of the message as well, so
        // that the projection can never be written with a version that sorts before every real one.
        Envelope envelope = mock(Envelope.class);
        when(envelope.eventType()).thenReturn("donors.eligibility.changed");
        when(envelope.schemaVersion()).thenReturn(1);
        when(envelope.aggregateId()).thenReturn(DONOR.toString());
        when(envelope.aggregateVersion()).thenReturn(-1L);
        when(envelope.payload()).thenReturn(JSON.readTree(
                "{\"donorId\":\"" + DONOR + "\",\"eligible\":true,\"profileComplete\":true}"));

        assertThatThrownBy(() -> EligibilityChangedMessage.from(envelope))
                .isInstanceOf(NonRetryableMessageException.class).message().contains("negative");
    }

    @Test
    void theErrorTextNeverEchoesTheContentOfTheMessage() {
        String secretSubject = "sub-secret-4711";
        String payload = "{\"donorId\":\"" + DONOR + "\",\"userId\":\"" + secretSubject
                + "\",\"eligible\":\"maybe\",\"profileComplete\":true,\"nextEligibleDate\":\"not-a-date\"}";

        assertThatThrownBy(() -> EligibilityChangedMessage.from(valid(payload)))
                .isInstanceOf(NonRetryableMessageException.class)
                .message().doesNotContain(secretSubject).doesNotContain(DONOR.toString())
                .doesNotContain("not-a-date").doesNotContain("maybe");
    }
}
