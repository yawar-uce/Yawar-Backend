package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import ec.yawar.campaigns.application.CampaignAutomation;
import ec.yawar.campaigns.application.CampaignAutomation.Draft;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.CampaignStore.Filter;
import ec.yawar.campaigns.domain.Audience;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The messages that move a campaign without a person: the alerts of ms-inventory and ms-analytics create a draft, and
 * the number of ms-donors makes it READY. Against the real MongoDB and RabbitMQ; the other services are played by the
 * test, which publishes what they would.
 */
class CampaignConsumersIT extends AbstractCampaignsIT {

    private static final String BANK = "9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d";

    @Autowired CampaignStore store;
    @Autowired CampaignAutomation automation;
    @Autowired List<BaseConsumer> consumers;

    // --- alerts ----------------------------------------------------------------------------------------------------

    @Test
    void aCriticalStockPublishedByMsInventoryBecomesADraftForThatBank() {
        rabbit.send("yawar.events", "inventory.stock.critical", message(stockCritical("O_NEG", BANK)));

        eventually(() -> assertThat(campaigns()).isEqualTo(1));
        Campaign draft = only();
        assertThat(draft.status()).isEqualTo(CampaignStatus.DRAFT);
        assertThat(draft.origin()).isEqualTo(CampaignOrigin.STOCK_ALERT);
        assertThat(draft.bloodType()).isEqualTo(BloodType.O_NEG);
        assertThat(draft.pointId()).isEqualTo(UUID.fromString(BANK));
        assertThat(draft.demo()).isFalse();
        assertThat(draft.createdAt()).isEqualTo(NOW);
        assertThat(outbox("donors.resolve-audience")).singleElement().isEqualTo(JSON.readTree("""
                {"audienceId": "%s", "mode": "COUNT", "bloodType": "O_NEG", "pointId": "%s"}
                """.formatted(draft.audience().requestId(), BANK)));
    }

    @Test
    void aShortageForecastPublishedByMsAnalyticsBecomesADraftForEveryPoint() {
        rabbit.send("yawar.events", "analytics.shortage.predicted", message(shortage("A_POS", "2090-03-06", true)));

        eventually(() -> assertThat(campaigns()).isEqualTo(1));
        Campaign draft = only();
        assertThat(draft.origin()).isEqualTo(CampaignOrigin.SHORTAGE_FORECAST);
        assertThat(draft.bloodType()).isEqualTo(BloodType.A_POS);
        assertThat(draft.pointId()).isNull();
        assertThat(draft.forecastWeek()).isEqualTo(LocalDate.parse("2090-03-06"));
        assertThat(draft.demo()).isTrue();
        assertThat(outbox("donors.resolve-audience")).hasSize(1);
    }

    @Test
    void theSameAlertDeliveredThreeTimesCreatesOneDraft_andASecondAlertNone() {
        Envelope alert = stockCritical("B_NEG", BANK);

        deliver("campaigns.alerts", alert);
        deliver("campaigns.alerts", alert);
        deliver("campaigns.alerts", alert);
        deliver("campaigns.alerts", stockCritical("B_NEG", BANK));

        assertThat(campaigns()).isEqualTo(1);
        assertThat(outbox("donors.resolve-audience")).hasSize(1);
        assertThat(mongo.getCollection("inbox").countDocuments()).isEqualTo(2);
    }

    @Test
    void anAlertOfADemoBankMarksTheDraft_andUnknownMembersAreIgnored() {
        Envelope alert = stockCritical("O_POS", BANK);
        ((ObjectNode) alert.payload()).put("demo", true).put("somethingNew", "ignored");

        deliver("campaigns.alerts", alert);

        assertThat(only().demo()).isTrue();
    }

    @Test
    void ofManySimultaneousAlertsForTheSameTypeAndBankOneDraftIsBorn() throws Exception {
        int alerts = 10;
        UUID bank = UUID.fromString(BANK);
        CyclicBarrier together = new CyclicBarrier(alerts);
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < alerts; i++) {
            tasks.add(() -> {
                together.await();
                // What the consumer would do; a loser fails and its message would come back through the retry queue.
                Throwable failure = catchThrowable(() -> automation.stockCritical(BloodType.AB_NEG, bank, false));
                return failure != null ? failure : automation.stockCritical(BloodType.AB_NEG, bank, false);
            });
        }
        List<Object> outcomes = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(alerts)) {
            for (Future<Object> future : pool.invokeAll(tasks)) {
                outcomes.add(future.get());
            }
        }

        assertThat(campaigns()).isEqualTo(1);
        assertThat(outbox("donors.resolve-audience")).hasSize(1);
        assertThat(store.search(new Filter(CampaignStatus.DRAFT, BloodType.AB_NEG, bank), 0, 5).total()).isEqualTo(1);
        // Whoever did not create it, failed (and is retried) or saw the open one: nobody created a second.
        assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome)
                .isNotEqualTo(Draft.CREATED).isNotEqualTo(Draft.WAITING));
        assertThat(automation.stockCritical(BloodType.AB_NEG, bank, false)).isEqualTo(Draft.ALREADY_OPEN);
    }

    @Test
    void anAlertThatBreaksItsContractIsDeadLetteredAtOnceAndCreatesNothing() {
        Envelope noBank = stockCritical("O_NEG", BANK);
        ((ObjectNode) noBank.payload()).remove("bankId");
        Envelope badType = stockCritical("O+", BANK);
        Envelope badWeek = shortage("A_POS", "next week", false);
        Envelope noDemo = shortage("A_POS", "2090-03-06", false);
        ((ObjectNode) noDemo.payload()).remove("demo");
        while (rabbit.receive("campaigns.alerts.dlq", 100) != null) {
            // left by an earlier test
        }

        for (Envelope broken : List.of(noBank, badType, badWeek, noDemo)) {
            deliver("campaigns.alerts", broken);
        }

        List<String> dead = new ArrayList<>();
        for (Message message = rabbit.receive("campaigns.alerts.dlq", 2000); message != null;
                message = rabbit.receive("campaigns.alerts.dlq", 500)) {
            dead.add(codec.read(message.getBody()).eventId().toString());
        }
        assertThat(dead).containsExactlyInAnyOrder(noBank.eventId().toString(), badType.eventId().toString(),
                badWeek.eventId().toString(), noDemo.eventId().toString());
        assertThat(campaigns()).isZero();
        assertThat(outbox("donors.resolve-audience")).isEmpty();
    }

    // --- the number ------------------------------------------------------------------------------------------------

    @Test
    void theNumberSentByMsDonorsMakesTheDraftReady_andNothingIsLaunchedAlone() {
        deliver("campaigns.alerts", stockCritical("O_NEG", BANK));
        Campaign draft = only();
        moveClockTo(NOW.plusSeconds(3));

        rabbit.send("yawar.commands", "campaigns.audience-resolved",
                message(counted(draft.audience().requestId(), 42)));

        eventually(() -> assertThat(only().status()).isEqualTo(CampaignStatus.READY));
        Campaign ready = only();
        assertThat(ready.audience()).isEqualTo(Audience.counted(42, NOW.plusSeconds(3)));
        assertThat(ready.version()).isEqualTo(2);
        // yawar.campaigns.auto-launch is false unless somebody turns it on.
        assertThat(outboxDocuments("campaigns.campaign.launched")).isEmpty();
        assertThat(outbox("donors.resolve-audience")).hasSize(1);
    }

    @Test
    void aNumberDeliveredTwiceAndANumberForAQuestionNobodyAskedChangeNothing() {
        deliver("campaigns.alerts", stockCritical("O_NEG", BANK));
        Campaign draft = only();
        Envelope answer = counted(draft.audience().requestId(), 42);

        deliver("campaigns.commands", answer);
        deliver("campaigns.commands", answer);
        deliver("campaigns.commands", counted(draft.audience().requestId(), 7));
        deliver("campaigns.commands", counted(UUID.randomUUID(), 99));

        assertThat(only().audience().total()).isEqualTo(42);
        assertThat(only().version()).isEqualTo(2);
    }

    @Test
    void anAnswerThatBreaksItsContractIsDeadLetteredAtOnce() {
        deliver("campaigns.alerts", stockCritical("O_NEG", BANK));
        Campaign draft = only();
        Envelope negative = counted(draft.audience().requestId(), -1);
        Envelope withATypeItMayNeverRepeat = counted(draft.audience().requestId(), 42);
        ((ObjectNode) withATypeItMayNeverRepeat.payload()).put("bloodType", "O_NEG");
        Envelope noTotal = counted(draft.audience().requestId(), 42);
        ((ObjectNode) noTotal.payload()).remove("total");
        while (rabbit.receive("campaigns.commands.dlq", 100) != null) {
            // left by an earlier test
        }

        for (Envelope broken : List.of(negative, withATypeItMayNeverRepeat, noTotal)) {
            deliver("campaigns.commands", broken);
        }

        int dead = 0;
        for (Message message = rabbit.receive("campaigns.commands.dlq", 2000); message != null;
                message = rabbit.receive("campaigns.commands.dlq", 500)) {
            dead++;
        }
        assertThat(dead).isEqualTo(3);
        assertThat(only()).isEqualTo(draft);
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    private Campaign only() {
        List<Campaign> all = store.search(Filter.none(), 0, 5).items();
        assertThat(all).hasSize(1);
        return all.get(0);
    }

    /** Polls until the assertion holds; when it never does, it fails as the assertion itself. */
    private static void eventually(Runnable assertion) {
        long deadline = System.nanoTime() + PATIENCE.toNanos();
        while (System.nanoTime() < deadline) {
            try {
                assertion.run();
                return;
            } catch (AssertionError notYet) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
        }
        assertion.run();
    }

    private Envelope stockCritical(String bloodType, String bankId) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("bankId", bankId);
        payload.put("bloodType", bloodType);
        payload.put("component", "RBC");
        payload.put("available", 2);
        payload.put("minimum", 5);
        return envelope("inventory.stock.critical", bankId + ":" + bloodType + ":RBC", "ms-inventory", payload);
    }

    private Envelope shortage(String bloodType, String weekStart, boolean demo) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("bloodType", bloodType);
        payload.put("component", "RBC");
        payload.put("weekStart", weekStart);
        payload.put("forecastDemand", 31.5);
        payload.put("low", 24.0);
        payload.put("high", 40.2);
        payload.put("availableUnits", 12);
        payload.put("modelVersion", 3);
        payload.put("dataset", demo ? "DEMO" : "REAL");
        payload.put("demo", demo);
        return envelope("analytics.shortage.predicted", bloodType + ":RBC:" + weekStart, "ms-analytics", payload);
    }

    private Envelope counted(UUID audienceId, int total) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("audienceId", audienceId.toString());
        payload.put("mode", "COUNT");
        payload.put("total", total);
        return envelope("campaigns.audience-resolved", audienceId.toString(), "ms-donors", payload);
    }

    private static Envelope envelope(String type, String aggregateId, String producer, JsonNode payload) {
        return new Envelope(UUID.randomUUID(), type, aggregateId, 1, Instant.now(), 1, "corr-" + UUID.randomUUID(),
                null, null, producer, payload);
    }

    private Message message(Envelope envelope) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(envelope.eventId().toString());
        return new Message(codec.write(envelope), properties);
    }

    /** Hands the message to the consumer of that queue in this thread, as the listener container would. */
    private void deliver(String queue, Envelope envelope) {
        consumers.stream().filter(consumer -> queue.equals(consumer.queue())).findFirst().orElseThrow()
                .onMessage(message(envelope));
    }
}
