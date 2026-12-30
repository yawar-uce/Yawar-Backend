package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import ec.yawar.campaigns.application.CampaignAlreadyOpenException;
import ec.yawar.campaigns.application.StaleCampaignException;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.CampaignStore.Filter;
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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The campaigns in a real MongoDB. The two rules that must survive concurrency are held by the database: one open
 * campaign per blood type and point (a partial unique index) and no lost update (the version in the filter of the write).
 */
class CampaignStoreIT extends AbstractCampaignsIT {

    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    private static final UUID POINT = UUID.randomUUID();

    @Autowired CampaignStore store;

    // --- round trip ------------------------------------------------------------------------------------------------

    @Test
    void aCampaignIsReadBackAsItWasWritten_inEveryStatus() {
        UUID question = UUID.randomUUID();
        Campaign draft = Campaign.draft(UUID.randomUUID(), CampaignOrigin.SHORTAGE_FORECAST, true,
                new Definition(BloodType.AB_NEG, null, TEMPLATE, 21), LocalDate.parse("2090-03-06"), question, NOW);
        store.insert(draft);
        assertThat(store.find(draft.id())).contains(draft);

        Campaign ready = draft.counted(question, 42, NOW.plusSeconds(3));
        store.update(ready);
        assertThat(store.find(draft.id())).contains(ready);

        Campaign active = ready.launch(TEMPLATE, UUID.randomUUID(), NOW.plusSeconds(60));
        store.update(active);
        assertThat(store.find(draft.id())).contains(active);

        Campaign closed = active.close(CloseReason.NO_RECIPIENTS, NOW.plusSeconds(90));
        store.update(closed);
        assertThat(store.find(draft.id())).contains(closed);

        Campaign cancelled = draft(BloodType.O_POS, POINT).cancel(NOW.plusSeconds(5));
        store.insert(cancelled);
        assertThat(store.find(cancelled.id())).contains(cancelled);

        assertThat(store.find(UUID.randomUUID())).isEmpty();
    }

    // --- one open campaign per blood type and point ----------------------------------------------------------------

    @Test
    void aSecondOpenCampaignForTheSameTypeAndPointIsRefused() {
        Campaign first = draft(BloodType.O_NEG, POINT);
        store.insert(first);

        CampaignAlreadyOpenException refused = (CampaignAlreadyOpenException) catchThrowable(
                () -> store.insert(draft(BloodType.O_NEG, POINT)));

        assertThat(refused).isNotNull();
        assertThat(refused.bloodType()).isEqualTo(BloodType.O_NEG);
        assertThat(refused.pointId()).isEqualTo(POINT);
        assertThat(mongo.getCollection("campaigns").countDocuments()).isEqualTo(1);
    }

    @Test
    void theRuleHoldsWhileTheFirstIsDraftReadyOrActive() {
        Campaign draft = draft(BloodType.O_NEG, POINT);
        store.insert(draft);
        Campaign ready = draft.counted(draft.audience().requestId(), 9, NOW);
        store.update(ready);
        assertThatThrownBy(() -> store.insert(draft(BloodType.O_NEG, POINT)))
                .isInstanceOf(CampaignAlreadyOpenException.class);

        store.update(ready.launch(TEMPLATE, UUID.randomUUID(), NOW));
        assertThatThrownBy(() -> store.insert(draft(BloodType.O_NEG, POINT)))
                .isInstanceOf(CampaignAlreadyOpenException.class);
        assertThat(mongo.getCollection("campaigns").countDocuments()).isEqualTo(1);
    }

    @Test
    void anotherTypeOrAnotherPointIsAnotherCampaign_andEveryPointIsOneMoreValue() {
        store.insert(draft(BloodType.O_NEG, POINT));

        store.insert(draft(BloodType.O_POS, POINT));
        store.insert(draft(BloodType.O_NEG, UUID.randomUUID()));
        store.insert(draft(BloodType.O_NEG, null));

        assertThat(mongo.getCollection("campaigns").countDocuments()).isEqualTo(4);
        assertThatThrownBy(() -> store.insert(draft(BloodType.O_NEG, null)))
                .isInstanceOf(CampaignAlreadyOpenException.class);
        assertThat(mongo.getCollection("campaigns").countDocuments()).isEqualTo(4);
    }

    @Test
    void onceTheFirstIsClosedOrCancelledAnotherCanBeOpened() {
        Campaign first = draft(BloodType.O_NEG, POINT);
        store.insert(first);
        store.update(first.cancel(NOW));
        Campaign second = draft(BloodType.O_NEG, POINT);
        store.insert(second);
        Campaign active = second.counted(second.audience().requestId(), 9, NOW).launch(TEMPLATE, UUID.randomUUID(), NOW);
        store.update(second.counted(second.audience().requestId(), 9, NOW));
        store.update(active);
        store.update(active.close(CloseReason.MANUAL, NOW));

        store.insert(draft(BloodType.O_NEG, POINT));

        assertThat(mongo.getCollection("campaigns").countDocuments()).isEqualTo(3);
    }

    @Test
    void anEditCannotTakeTheTypeAndPointOfAnotherOpenCampaign() {
        store.insert(draft(BloodType.O_NEG, POINT));
        Campaign other = draft(BloodType.A_POS, POINT);
        store.insert(other);

        assertThatThrownBy(() -> store.update(
                other.edit(new Definition(BloodType.O_NEG, POINT, TEMPLATE, 14), UUID.randomUUID())))
                .isInstanceOf(CampaignAlreadyOpenException.class);

        assertThat(store.find(other.id())).contains(other);
    }

    @Test
    void ofManySimultaneousCampaignsForTheSameTypeAndPointOneIsStored() throws Exception {
        int threads = 12;
        CyclicBarrier together = new CyclicBarrier(threads);
        List<Callable<Throwable>> tasks = IntStream.range(0, threads).<Callable<Throwable>>mapToObj(i -> () -> {
            Campaign campaign = draft(BloodType.B_NEG, POINT);
            together.await();
            return catchThrowable(() -> store.insert(campaign));
        }).toList();
        List<Throwable> outcomes = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (Future<Throwable> future : pool.invokeAll(tasks)) {
                outcomes.add(future.get());
            }
        }

        assertThat(outcomes).filteredOn(outcome -> outcome == null).hasSize(1);
        assertThat(outcomes).filteredOn(outcome -> outcome != null)
                .hasSize(threads - 1).allSatisfy(outcome -> assertThat(outcome)
                        .isInstanceOf(CampaignAlreadyOpenException.class));
        assertThat(mongo.getCollection("campaigns").countDocuments()).isEqualTo(1);
    }

    @Test
    void theRuleIsAPartialUniqueIndexOfTheDatabase() {
        List<Document> indexes = mongo.getCollection("campaigns").listIndexes().into(new ArrayList<>());

        assertThat(indexes).filteredOn(index -> "uq_campaign_open".equals(index.getString("name")))
                .singleElement().satisfies(index -> {
                    assertThat(index.getBoolean("unique")).isTrue();
                    assertThat(index.get("partialFilterExpression")).isNotNull();
                    assertThat(index.get("key", Document.class).keySet()).hasSize(2);
                });
    }

    // --- no lost update -------------------------------------------------------------------------------------------

    @Test
    void aWriteFromAnOldVersionIsRefusedAndChangesNothing() {
        Campaign draft = draft(BloodType.O_NEG, POINT);
        store.insert(draft);
        Campaign ready = draft.counted(draft.audience().requestId(), 9, NOW);
        store.update(ready);

        // Somebody who still holds the draft cancels it.
        assertThatThrownBy(() -> store.update(draft.cancel(NOW))).isInstanceOf(StaleCampaignException.class);

        assertThat(store.find(draft.id())).contains(ready);
    }

    @Test
    void aWriteToACampaignThatDoesNotExistIsRefused() {
        Campaign never = draft(BloodType.O_NEG, POINT);

        assertThatThrownBy(() -> store.update(never.cancel(NOW))).isInstanceOf(StaleCampaignException.class);
        assertThat(mongo.getCollection("campaigns").countDocuments()).isZero();
    }

    @Test
    void ofTwoSimultaneousChangesToTheSameVersionOneWins() throws Exception {
        Campaign draft = draft(BloodType.O_NEG, POINT);
        store.insert(draft);
        Campaign ready = draft.counted(draft.audience().requestId(), 9, NOW);
        store.update(ready);
        CyclicBarrier together = new CyclicBarrier(2);
        List<Callable<Throwable>> tasks = List.of(
                () -> {
                    together.await();
                    return catchThrowable(() -> store.update(ready.cancel(NOW)));
                },
                () -> {
                    together.await();
                    return catchThrowable(() -> store.update(ready.launch(TEMPLATE, UUID.randomUUID(), NOW)));
                });
        List<Throwable> outcomes = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (Future<Throwable> future : pool.invokeAll(tasks)) {
                outcomes.add(future.get());
            }
        }

        assertThat(outcomes).filteredOn(outcome -> outcome == null).hasSize(1);
        assertThat(outcomes).filteredOn(outcome -> outcome != null).singleElement()
                .isInstanceOf(StaleCampaignException.class);
        assertThat(store.find(draft.id())).hasValueSatisfying(stored -> {
            assertThat(stored.version()).isEqualTo(3);
            assertThat(stored.status()).isIn(CampaignStatus.CANCELLED, CampaignStatus.ACTIVE);
        });
    }

    // --- queries --------------------------------------------------------------------------------------------------

    @Test
    void theOpenCampaignOfATypeAndPointIsFound_andAFinishedOneIsNot() {
        Campaign cancelled = draft(BloodType.O_NEG, POINT).cancel(NOW);
        store.insert(cancelled);
        assertThat(store.findOpen(BloodType.O_NEG, POINT)).isEmpty();

        Campaign open = draft(BloodType.O_NEG, POINT);
        Campaign everyPoint = draft(BloodType.O_NEG, null);
        store.insert(open);
        store.insert(everyPoint);

        assertThat(store.findOpen(BloodType.O_NEG, POINT)).contains(open);
        assertThat(store.findOpen(BloodType.O_NEG, null)).contains(everyPoint);
        assertThat(store.findOpen(BloodType.O_POS, POINT)).isEmpty();
        assertThat(store.findOpen(BloodType.O_NEG, UUID.randomUUID())).isEmpty();
    }

    @Test
    void aCampaignIsFoundByTheQuestionItIsWaitingFor() {
        Campaign draft = draft(BloodType.O_NEG, POINT);
        store.insert(draft);
        UUID first = draft.audience().requestId();
        assertThat(store.findByAudienceRequest(first)).contains(draft);

        Campaign ready = draft.counted(first, 9, NOW);
        store.update(ready);
        // Answered: the question is no longer in flight.
        assertThat(store.findByAudienceRequest(first)).isEmpty();

        UUID again = UUID.randomUUID();
        Campaign recounting = ready.recount(again);
        store.update(recounting);

        assertThat(store.findByAudienceRequest(again)).contains(recounting);
        assertThat(store.findByAudienceRequest(first)).isEmpty();
        assertThat(store.findByAudienceRequest(UUID.randomUUID())).isEmpty();
    }

    @Test
    void theEndOfTheLastCampaignOfATypeAndPointIsKnown() {
        assertThat(store.lastEndedAt(BloodType.O_NEG, POINT)).isEmpty();

        store.insert(draft(BloodType.O_NEG, POINT).cancel(NOW.minus(Duration.ofDays(9))));
        Campaign closed = draft(BloodType.O_NEG, POINT);
        closed = closed.counted(closed.audience().requestId(), 9, NOW).launch(TEMPLATE, UUID.randomUUID(), NOW)
                .close(CloseReason.EXPIRED, NOW.minus(Duration.ofDays(2)));
        store.insert(closed);
        store.insert(draft(BloodType.O_NEG, POINT).cancel(NOW.minus(Duration.ofDays(5))));
        // Not of this type and point.
        store.insert(draft(BloodType.O_NEG, null).cancel(NOW));
        store.insert(draft(BloodType.A_NEG, POINT).cancel(NOW));
        // Open: it has not ended.
        store.insert(draft(BloodType.O_NEG, POINT));

        assertThat(store.lastEndedAt(BloodType.O_NEG, POINT)).contains(NOW.minus(Duration.ofDays(2)));
        assertThat(store.lastEndedAt(BloodType.O_NEG, null)).contains(NOW);
        assertThat(store.lastEndedAt(BloodType.B_POS, POINT)).isEmpty();
    }

    @Test
    void theListIsNewestFirstThenById_inPages() {
        List<Campaign> all = new ArrayList<>();
        BloodType[] types = BloodType.values();
        for (int i = 0; i < 5; i++) {
            Campaign campaign = draftAt(types[i], POINT, NOW.plusSeconds(i));
            store.insert(campaign);
            all.add(campaign);
        }
        // Two born in the same instant: the id decides.
        Campaign twinA = draftAt(types[5], POINT, NOW.plusSeconds(10));
        Campaign twinB = draftAt(types[6], POINT, NOW.plusSeconds(10));
        store.insert(twinA);
        store.insert(twinB);
        List<UUID> expected = new ArrayList<>();
        expected.add(twinA.id().toString().compareTo(twinB.id().toString()) > 0 ? twinA.id() : twinB.id());
        expected.add(expected.get(0).equals(twinA.id()) ? twinB.id() : twinA.id());
        for (int i = 4; i >= 0; i--) {
            expected.add(all.get(i).id());
        }

        CampaignStore.Page first = store.search(Filter.none(), 0, 3);
        CampaignStore.Page second = store.search(Filter.none(), 1, 3);
        CampaignStore.Page third = store.search(Filter.none(), 2, 3);

        assertThat(first.total()).isEqualTo(7);
        assertThat(third.total()).isEqualTo(7);
        assertThat(first.items()).extracting(Campaign::id).containsExactlyElementsOf(expected.subList(0, 3));
        assertThat(second.items()).extracting(Campaign::id).containsExactlyElementsOf(expected.subList(3, 6));
        assertThat(third.items()).extracting(Campaign::id).containsExactlyElementsOf(expected.subList(6, 7));
        assertThat(store.search(Filter.none(), 3, 3).items()).isEmpty();
    }

    @Test
    void theFiltersCombine_andAPointNeverSelectsTheCampaignsForEveryPoint() {
        UUID otherPoint = UUID.randomUUID();
        Campaign draftHere = draft(BloodType.O_NEG, POINT);
        Campaign cancelledHere = draft(BloodType.A_POS, POINT).cancel(NOW);
        Campaign draftThere = draft(BloodType.O_NEG, otherPoint);
        Campaign draftEverywhere = draft(BloodType.O_NEG, null);
        for (Campaign campaign : List.of(draftHere, cancelledHere, draftThere, draftEverywhere)) {
            store.insert(campaign);
        }

        assertThat(store.search(new Filter(CampaignStatus.DRAFT, null, null), 0, 20).items())
                .extracting(Campaign::id).containsExactlyInAnyOrder(draftHere.id(), draftThere.id(), draftEverywhere.id());
        assertThat(store.search(new Filter(null, BloodType.O_NEG, null), 0, 20).total()).isEqualTo(3);
        assertThat(store.search(new Filter(null, null, POINT), 0, 20).items())
                .extracting(Campaign::id).containsExactlyInAnyOrder(draftHere.id(), cancelledHere.id());
        assertThat(store.search(new Filter(CampaignStatus.DRAFT, BloodType.O_NEG, POINT), 0, 20).items())
                .extracting(Campaign::id).containsExactly(draftHere.id());
        assertThat(store.search(new Filter(CampaignStatus.CLOSED, null, null), 0, 20))
                .isEqualTo(new CampaignStore.Page(List.of(), 0));
    }

    @Test
    void theActiveCampaignsWhoseLastDayHasPassedAreFound_theOldestFirst() {
        Campaign longAgo = active(BloodType.O_NEG, NOW.minus(Duration.ofDays(20)));
        Campaign justNow = active(BloodType.O_POS, NOW.minus(Duration.ofDays(14)));
        Campaign stillOpen = active(BloodType.A_NEG, NOW.minus(Duration.ofDays(14)).plusSeconds(1));
        Campaign alreadyClosed = active(BloodType.A_POS, NOW.minus(Duration.ofDays(30)))
                .close(CloseReason.MANUAL, NOW.minus(Duration.ofDays(25)));
        for (Campaign campaign : List.of(justNow, stillOpen, longAgo, alreadyClosed)) {
            store.insert(campaign);
        }
        store.insert(draft(BloodType.B_NEG, POINT));

        assertThat(store.expired(NOW, 10)).containsExactly(longAgo, justNow);
        assertThat(store.expired(NOW, 1)).containsExactly(longAgo);
        assertThat(store.expired(NOW.minus(Duration.ofDays(7)), 10)).isEmpty();
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private static Campaign draft(BloodType type, UUID pointId) {
        return draftAt(type, pointId, NOW);
    }

    private static Campaign draftAt(BloodType type, UUID pointId, Instant at) {
        return Campaign.draft(UUID.randomUUID(), CampaignOrigin.MANUAL, false,
                new Definition(type, pointId, TEMPLATE, 14), null, UUID.randomUUID(), at);
    }

    /** Launched at that instant, for 14 days. */
    private static Campaign active(BloodType type, Instant launchedAt) {
        Campaign draft = draftAt(type, POINT, launchedAt);
        return draft.counted(draft.audience().requestId(), 9, launchedAt)
                .launch(TEMPLATE, UUID.randomUUID(), launchedAt);
    }
}
