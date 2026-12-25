package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.campaigns.application.CampaignSettings;
import ec.yawar.campaigns.application.InvitationSettings;
import ec.yawar.platform.inbox.ConsumerTopology;
import org.springframework.amqp.core.Declarables;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The queues of this service, each with its retry queue and its dead-letter queue (docs/asyncapi/ms-campaigns.yaml). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({CampaignSettings.class, InvitationSettings.class})
class MessagingConfig {

    /** The answers other services send to this one, on {@code yawar.commands}. */
    @Bean
    Declarables campaignsCommandsQueues() {
        return ConsumerTopology.commands(AudienceResolvedConsumer.QUEUE_NAME, AudienceResolvedConsumer.EVENT_TYPE,
                AudienceResolvedConsumer.INVITATION_OUTCOME);
    }

    /** The alerts that create a draft, on {@code yawar.events}. */
    @Bean
    Declarables campaignsAlertsQueues() {
        return ConsumerTopology.events(AlertsConsumer.QUEUE_NAME, AlertsConsumer.STOCK_CRITICAL,
                AlertsConsumer.SHORTAGE_PREDICTED);
    }

    /** The appointments and donations that count as results of a campaign, on {@code yawar.events}. */
    @Bean
    Declarables campaignsAppointmentsQueues() {
        return ConsumerTopology.events(AppointmentEventsConsumer.QUEUE_NAME, AppointmentEventsConsumer.BOOKED,
                AppointmentEventsConsumer.CANCELLED, AppointmentEventsConsumer.DONATION);
    }

    /** What ms-donors tells about a donor this service may have invited, on {@code yawar.events}. */
    @Bean
    Declarables campaignsDonorsQueues() {
        return ConsumerTopology.events(DonorConsentConsumer.QUEUE_NAME, DonorConsentConsumer.CONSENT_REVOKED);
    }
}
