package ec.yawar.notifications.infrastructure.messaging;

import ec.yawar.platform.inbox.ConsumerTopology;
import java.util.stream.Stream;
import org.springframework.amqp.core.Declarables;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Quorum queues of this service, each with its {@code .retry} (30 s) and {@code .dlq} (after 5 attempts). */
@Configuration(proxyBeanMethods = false)
class MessagingConfig {

    @Bean
    Declarables donorQueues() {
        return ConsumerTopology.events(DonorEventsConsumer.QUEUE, DonorEventsConsumer.REGISTERED,
                DonorEventsConsumer.GRANTED, DonorEventsConsumer.REVOKED, DonorEventsConsumer.ELIGIBILITY);
    }

    @Bean
    Declarables appointmentQueues() {
        return ConsumerTopology.events(AppointmentEventsConsumer.QUEUE, AppointmentEventsConsumer.BOOKED,
                AppointmentEventsConsumer.CANCELLED, AppointmentEventsConsumer.DONATION);
    }

    @Bean
    Declarables commandQueues() {
        return ConsumerTopology.commands(InvitationCommandsConsumer.QUEUE, InvitationCommandsConsumer.SEND_INVITATION);
    }

    @Bean
    Declarables staffQueues() {
        return ConsumerTopology.events(StaffEventsConsumer.QUEUE, Stream.concat(
                Stream.of(StaffEventsConsumer.STOCK_CRITICAL), StaffEventsConsumer.REQUESTS.keySet().stream().sorted())
                .toArray(String[]::new));
    }
}
