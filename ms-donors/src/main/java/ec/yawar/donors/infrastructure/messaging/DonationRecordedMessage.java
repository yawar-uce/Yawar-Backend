package ec.yawar.donors.infrastructure.messaging;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The {@code appointments.donation.recorded} event of ms-appointments as this service reads it: the contract is the
 * {@code DonationRecorded} message of docs/asyncapi/ms-appointments.yaml. The envelope's {@code aggregateId} is the
 * appointment; {@code date} is the local date (America/Guayaquil) of {@code donatedAt} and the one that counts for the
 * minimum interval.
 *
 * <p>Parsing is strict about what the contract requires: a message that does not fit can never succeed, so every
 * violation is a {@link NonRetryableMessageException} and the platform sends it to the dead-letter queue at once. The
 * texts never echo the content of the message (it holds identifiers of a person). Unknown payload fields are ignored
 * (additive evolution).
 */
public record DonationRecordedMessage(UUID donationId, UUID appointmentId, UUID donorId, UUID pointId,
                                      Instant donatedAt, LocalDate date) {

    public static final String EVENT_TYPE = "appointments.donation.recorded";
    static final int SCHEMA_VERSION = 1;

    /** @throws NonRetryableMessageException when the envelope does not carry a valid DonationRecorded */
    public static DonationRecordedMessage from(Envelope envelope) {
        if (!EVENT_TYPE.equals(envelope.eventType())) {
            throw invalid("unexpected event type");
        }
        if (envelope.schemaVersion() != SCHEMA_VERSION) {
            throw invalid("unsupported schema version");
        }
        JsonNode payload = envelope.payload();
        if (!payload.isObject()) {
            throw invalid("payload is not an object");
        }
        UUID appointment = uuid(payload.get("appointmentId"), "appointmentId");
        if (!appointment.toString().equals(envelope.aggregateId())) {
            throw invalid("aggregateId is not the appointmentId");
        }
        return new DonationRecordedMessage(uuid(payload.get("donationId"), "donationId"), appointment,
                uuid(payload.get("donorId"), "donorId"), uuid(payload.get("pointId"), "pointId"),
                instant(payload.get("donatedAt")), date(payload.get("date")));
    }

    private static UUID uuid(JsonNode node, String field) {
        if (node == null || !node.isString()) {
            throw invalid(field + " is missing or not a string");
        }
        try {
            return UUID.fromString(node.asString());
        } catch (IllegalArgumentException e) {
            throw invalid(field + " is not a UUID");
        }
    }

    private static Instant instant(JsonNode node) {
        if (node == null || !node.isString()) {
            throw invalid("donatedAt is missing or not a string");
        }
        try {
            return Instant.parse(node.asString());
        } catch (DateTimeParseException e) {
            throw invalid("donatedAt is not an ISO instant");
        }
    }

    private static LocalDate date(JsonNode node) {
        if (node == null || !node.isString()) {
            throw invalid("date is missing or not a string");
        }
        try {
            return LocalDate.parse(node.asString());
        } catch (DateTimeParseException e) {
            throw invalid("date is not an ISO date");
        }
    }

    private static NonRetryableMessageException invalid(String reason) {
        return new NonRetryableMessageException("invalid appointments.donation.recorded: " + reason);
    }
}
