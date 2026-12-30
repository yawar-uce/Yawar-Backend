package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.CampaignAutomation;
import ec.yawar.campaigns.application.CampaignAutomation.Draft;
import ec.yawar.campaigns.application.CampaignExpiry;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.campaigns.domain.CloseReason;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;

/**
 * A campaign closes by itself when its last day passes ({@code durationDays} after the launch). The schedule is off in
 * the tests: each one moves the clock and runs the expiry itself, never waits.
 */
class CampaignExpiryIT extends AbstractCampaignsIT {

    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    private static final UUID POINT = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
    private static final Instant LAST_DAY = NOW.plus(Duration.ofDays(14));

    @Autowired CampaignStore store;
    @Autowired CampaignExpiry expiry;
    @Autowired CampaignAutomation automation;
    @Autowired Environment environment;

    @Test
    void anActiveCampaignClosesItselfWhenItsLastDayHasPassed_andPublishesIt() {
        Campaign active = active(BloodType.O_NEG, NOW);

        moveClockTo(LAST_DAY.minusSeconds(1));
        assertThat(expiry.closeExpired()).isZero();
        assertThat(store.find(active.id())).contains(active);

        moveClockTo(LAST_DAY.plusSeconds(10));
        assertThat(expiry.closeExpired()).isEqualTo(1);

        Campaign closed = store.find(active.id()).orElseThrow();
        assertThat(closed).isEqualTo(active.close(CloseReason.EXPIRED, LAST_DAY.plusSeconds(10)));
        assertThat(closed.status()).isEqualTo(CampaignStatus.CLOSED);
        Document event = outboxDocuments("campaigns.campaign.closed").get(0);
        assertThat(outboxDocuments("campaigns.campaign.closed")).hasSize(1);
        assertThat(event.getString("aggregateId")).isEqualTo(active.id().toString());
        assertThat(((Number) event.get("aggregateVersion")).longValue()).isEqualTo(4);
        assertThat(JSON.readTree(event.getString("payload"))).isEqualTo(JSON.readTree("""
                {"campaignId": "%s", "origin": "MANUAL", "demo": false, "bloodType": "O_NEG", "pointId": "%s",
                 "launchedAt": "2090-03-04T15:00:00Z", "closedAt": "2090-03-18T15:00:10Z", "closeReason": "EXPIRED",
                 "totals": {"invited": {"value": 0, "masked": false}, "appointments": {"value": 0, "masked": false},
                            "donations": {"value": 0, "masked": false}}}
                """.formatted(active.id(), POINT)));
    }

    @Test
    void onlyTheActiveOnesExpire_andEachOneOnce() {
        Campaign draft = draft(BloodType.O_NEG);
        Campaign ready = draft(BloodType.O_POS);
        ready = ready.counted(ready.audience().requestId(), 9, NOW);
        store.update(ready);
        Campaign cancelled = active(BloodType.A_NEG, NOW).cancel(NOW.plusSeconds(5));
        store.update(cancelled);
        Campaign stillRunning = active(BloodType.A_POS, NOW.plus(Duration.ofDays(1)));
        Campaign first = active(BloodType.B_NEG, NOW);
        Campaign second = active(BloodType.B_POS, NOW.minus(Duration.ofDays(3)));
        moveClockTo(LAST_DAY);

        assertThat(expiry.closeExpired()).isEqualTo(2);
        assertThat(expiry.closeExpired()).isZero();

        assertThat(store.find(draft.id())).contains(draft);
        assertThat(store.find(ready.id())).contains(ready);
        assertThat(store.find(cancelled.id())).contains(cancelled);
        assertThat(store.find(stillRunning.id())).contains(stillRunning);
        assertThat(store.find(first.id()).orElseThrow().closeReason()).isEqualTo(CloseReason.EXPIRED);
        assertThat(store.find(second.id()).orElseThrow().closeReason()).isEqualTo(CloseReason.EXPIRED);
        assertThat(outboxDocuments("campaigns.campaign.closed")).extracting(event -> event.getString("aggregateId"))
                .containsExactlyInAnyOrder(first.id().toString(), second.id().toString());
    }

    @Test
    void severalInstancesRunningAtOnceCloseEachCampaignOnce() throws Exception {
        for (BloodType type : BloodType.values()) {
            active(type, NOW);
        }
        moveClockTo(LAST_DAY);
        int instances = 4;
        CyclicBarrier together = new CyclicBarrier(instances);
        List<Callable<Integer>> runs = new ArrayList<>();
        for (int i = 0; i < instances; i++) {
            runs.add(() -> {
                together.await();
                return expiry.closeExpired();
            });
        }
        int closed = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(instances)) {
            for (Future<Integer> run : pool.invokeAll(runs)) {
                closed += run.get();
            }
        }
        // A campaign an instance lost to another stays for the next run of the schedule: here, one more.
        closed += expiry.closeExpired();

        assertThat(closed).isEqualTo(BloodType.values().length);
        assertThat(outboxDocuments("campaigns.campaign.closed")).hasSize(BloodType.values().length)
                .extracting(event -> event.getString("aggregateId")).doesNotHaveDuplicates();
        assertThat(store.search(new CampaignStore.Filter(CampaignStatus.ACTIVE, null, null), 0, 5).total()).isZero();
    }

    @Test
    void theWaitForTheNextAutomaticDraftCountsFromTheExpiry() {
        active(BloodType.O_NEG, NOW);
        moveClockTo(LAST_DAY);
        assertThat(expiry.closeExpired()).isEqualTo(1);

        moveClockTo(LAST_DAY.plus(Duration.ofDays(6)));
        assertThat(automation.stockCritical(BloodType.O_NEG, POINT, false)).isEqualTo(Draft.WAITING);
        moveClockTo(LAST_DAY.plus(Duration.ofDays(7)));
        assertThat(automation.stockCritical(BloodType.O_NEG, POINT, false)).isEqualTo(Draft.CREATED);
    }

    @Test
    void theScheduleIsOffInTheTests_soNoCampaignIsClosedBehindATest() {
        assertThat(environment.getProperty("yawar.campaigns.expiry-cron")).isEqualTo("-");
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    private Campaign draft(BloodType type) {
        Campaign draft = Campaign.draft(UUID.randomUUID(), CampaignOrigin.MANUAL, false,
                new Definition(type, POINT, TEMPLATE, 14), null, UUID.randomUUID(), NOW);
        store.insert(draft);
        return draft;
    }

    /** Version 3, launched at that instant for 14 days. */
    private Campaign active(BloodType type, Instant launchedAt) {
        Campaign draft = draft(type);
        Campaign ready = draft.counted(draft.audience().requestId(), 9, NOW);
        store.update(ready);
        Campaign active = ready.launch(TEMPLATE, UUID.randomUUID(), launchedAt);
        store.update(active);
        return active;
    }
}
