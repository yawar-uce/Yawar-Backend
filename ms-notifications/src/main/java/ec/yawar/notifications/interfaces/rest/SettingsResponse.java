package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.contact.Settings;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.contact.Contact;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Everything stored about the donor, except the messages. */
@Schema(name = "Settings")
record SettingsResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) UUID donorId,
        @Schema(requiredMode = RequiredMode.REQUIRED) Channel channel,
        @Schema(types = {"string", "null"}, allowableValues = {"EMAIL", "TELEGRAM"}) Channel effectiveChannel,
        @Schema(types = {"string", "null"}) String email,
        @Schema(requiredMode = RequiredMode.REQUIRED) Telegram telegram,
        @Schema(requiredMode = RequiredMode.REQUIRED) Consents consents,
        @Schema(types = {"boolean", "null"}) Boolean eligible,
        @Schema(requiredMode = RequiredMode.REQUIRED) List<Appointment> appointments,
        @Schema(requiredMode = RequiredMode.REQUIRED) boolean campaignInvitations,
        @Schema(requiredMode = RequiredMode.REQUIRED) long version) {

    @Schema(name = "TelegramSettings")
    record Telegram(
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean available,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean linked,
            @Schema(types = {"string", "null"}) String chatId,
            @Schema(types = {"string", "null"}, format = "date-time") Instant linkedAt) {
    }

    @Schema(name = "Consents")
    record Consents(
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean dataProcessing,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean communications) {
    }

    @Schema(name = "ReminderAppointment")
    record Appointment(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID appointmentId,
            @Schema(requiredMode = RequiredMode.REQUIRED) LocalDate date,
            @Schema(types = {"string", "null"}, format = "date-time") Instant startsAt,
            @Schema(types = {"string", "null"}) String pointName,
            @Schema(types = {"string", "null"}) String pointAddress,
            @Schema(types = {"string", "null"}, format = "date-time") Instant reminderAt) {

        static Appointment from(ec.yawar.notifications.domain.appointment.Appointment a) {
            return new Appointment(a.id(), a.visit().date(), a.visit().startsAt(), a.visit().pointName(),
                    a.visit().pointAddress(), a.remindAt());
        }
    }

    static SettingsResponse from(Settings settings) {
        Contact c = settings.contact();
        return new SettingsResponse(c.donorId(), c.channel(), c.effectiveChannel(), c.email(),
                new Telegram(settings.telegramAvailable(), c.chatId() != null, c.chatId(), c.linkedAt()),
                new Consents(!settings.recipient().erased(), settings.recipient().communications()),
                settings.recipient().eligible(),
                settings.appointments().stream().map(Appointment::from).toList(), settings.campaignInvitations(),
                c.version());
    }
}
