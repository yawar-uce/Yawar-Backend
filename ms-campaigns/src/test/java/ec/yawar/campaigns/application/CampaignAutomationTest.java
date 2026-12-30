package ec.yawar.campaigns.application;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.CampaignAutomation.Draft;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.Audience;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.campaigns.domain.CloseReason;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * What the service does by itself: an alert becomes a draft (one open per blood type and point, and a wait after the
 * last one ended), the number makes it READY, and only when it is turned on a small automatic campaign is launched
 * alone. Never a demo one. Time is a clock the test moves.
 */
class CampaignAutomationTest {

    private static final Instant NOW = Instant.parse("2027-01-11T14:00:00Z");
    private static final UUID BANK = UUID.randomUUID();
    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    private static final CampaignSettings OFF = new CampaignSettings(false, 200, Duration.ofDays(7));
    private static final CampaignSettings ON = new CampaignSettings(true, 200, Duration.ofDays(7));

    private final FakeStore store = new FakeStore();
    private final List<OutboxMessage> written = new ArrayList<>();
    private Instant now = NOW;

    // --- a stock alert ---------------------------------------------------------------------------------------------

    @Test
    void aStockAlertCreatesADraftForThatTypeAndBank_andAsksForItsNumber() {
        Draft outcome = automation(OFF).stockCritical(BloodType.O_NEG, BANK, false);

        assertThat(outcome).isEqualTo(Draft.CREATED);
        assertThat(store.all()).hasSize(1);
        Campaign draft = store.all().get(0);
        assertThat(draft).isEqualTo(new Campaign(draft.id(), CampaignStatus.DRAFT, CampaignOrigin.STOCK_ALERT, false,
                BloodType.O_NEG, BANK, "URGENT_NEED", TEMPLATE.version(), 14, null,
                Audience.pending(draft.audience().requestId()), NOW, null, null, null, null, null, 1));
        assertThat(written).hasSize(1);
        assertThat(written.get(0).eventType()).isEqualTo("donors.resolve-audience");
        assertThat(written.get(0).payload()).isEqualTo(payload(draft.audience().requestId(), "COUNT", "O_NEG", BANK));
    }

    @Test
    void anAlertWhileACampaignIsOpenForThatTypeAndBankCreatesNothing() {
        CampaignAutomation automation = automation(OFF);
        assertThat(automation.stockCritical(BloodType.O_NEG, BANK, false)).isEqualTo(Draft.CREATED);
        Campaign draft = store.all().get(0);

        assertThat(automation.stockCritical(BloodType.O_NEG, BANK, false)).isEqualTo(Draft.ALREADY_OPEN);
        store.update(draft.counted(draft.audience().requestId(), 9, NOW));
        assertThat(automation.stockCritical(BloodType.O_NEG, BANK, false)).isEqualTo(Draft.ALREADY_OPEN);
        store.update(store.find(draft.id()).orElseThrow().launch(TEMPLATE, UUID.randomUUID(), NOW));
        assertThat(automation.stockCritical(BloodType.O_NEG, BANK, false)).isEqualTo(Draft.ALREADY_OPEN);

        assertThat(store.all()).hasSize(1);
        assertThat(written).hasSize(1);
    }

    @Test
    void anotherTypeOrAnotherBankIsAnotherDraft() {
        CampaignAutomation automation = automation(OFF);
        automation.stockCritical(BloodType.O_NEG, BANK, false);

        assertThat(automation.stockCritical(BloodType.O_POS, BANK, false)).isEqualTo(Draft.CREATED);
        assertThat(automation.stockCritical(BloodType.O_NEG, UUID.randomUUID(), false)).isEqualTo(Draft.CREATED);

        assertThat(store.all()).hasSize(3);
        assertThat(written).hasSize(3);
    }

    @Test
    void afterACampaignEndsTheNextAutomaticDraftWaitsSevenDays() {
        CampaignAutomation automation = automation(OFF);
        store.insert(closed(BloodType.O_NEG, BANK, NOW));
        store.insert(draft(BloodType.A_POS, BANK).cancel(NOW));

        now = NOW.plus(Duration.ofDays(7)).minusSeconds(1);
        assertThat(automation.stockCritical(BloodType.O_NEG, BANK, false)).isEqualTo(Draft.WAITING);
        assertThat(automation.stockCritical(BloodType.A_POS, BANK, false)).isEqualTo(Draft.WAITING);
        assertThat(store.all()).hasSize(2);
        assertThat(written).isEmpty();

        now = NOW.plus(Duration.ofDays(7));
        assertThat(automation.stockCritical(BloodType.O_NEG, BANK, false)).isEqualTo(Draft.CREATED);
        assertThat(automation.stockCritical(BloodType.A_POS, BANK, false)).isEqualTo(Draft.CREATED);
        assertThat(store.all()).hasSize(4);
    }

    @Test
    void theWaitIsOfThatTypeAndBankOnly_andCountsFromTheLastEnd() {
        CampaignAutomation automation = automation(OFF);
        store.insert(closed(BloodType.O_NEG, BANK, NOW.minus(Duration.ofDays(30))));
        store.insert(closed(BloodType.O_NEG, BANK, NOW.minus(Duration.ofDays(2))));
        store.insert(closed(BloodType.B_POS, BANK, NOW.minus(Duration.ofDays(30))));

        assertThat(automation.stockCritical(BloodType.O_NEG, BANK, false)).isEqualTo(Draft.WAITING);
        assertThat(automation.stockCritical(BloodType.B_POS, BANK, false)).isEqualTo(Draft.CREATED);
        assertThat(automation.stockCritical(BloodType.O_NEG, UUID.randomUUID(), false)).isEqualTo(Draft.CREATED);
        assertThat(automation.shortagePredicted(BloodType.O_NEG, LocalDate.parse("2027-01-18"), false))
                .isEqualTo(Draft.CREATED);
    }

    @Test
    void theWaitIsConfigurable() {
        store.insert(closed(BloodType.O_NEG, BANK, NOW.minus(Duration.ofHours(30))));
        store.insert(closed(BloodType.O_POS, BANK, NOW));

        assertThat(automation(new CampaignSettings(false, 200, Duration.ofDays(1)))
                .stockCritical(BloodType.O_NEG, BANK, false)).isEqualTo(Draft.CREATED);
        assertThat(automation(new CampaignSettings(false, 200, Duration.ofDays(1)))
                .stockCritical(BloodType.O_POS, BANK, false)).isEqualTo(Draft.WAITING);
        assertThat(automation(new CampaignSettings(false, 200, Duration.ZERO))
                .stockCritical(BloodType.O_POS, BANK, false)).isEqualTo(Draft.CREATED);
    }

    @Test
    void aDemoAlertCreatesAMarkedDraft() {
        assertThat(automation(OFF).stockCritical(BloodType.O_NEG, BANK, true)).isEqualTo(Draft.CREATED);

        assertThat(store.all()).singleElement().satisfies(draft -> assertThat(draft.demo()).isTrue());
    }

    // --- a forecast ------------------------------------------------------------------------------------------------

    @Test
    void aForecastCreatesADraftForEveryPointWithItsWeek() {
        Draft outcome = automation(OFF).shortagePredicted(BloodType.A_POS, LocalDate.parse("2027-01-18"), true);

        assertThat(outcome).isEqualTo(Draft.CREATED);
        Campaign draft = store.all().get(0);
        assertThat(draft).isEqualTo(new Campaign(draft.id(), CampaignStatus.DRAFT, CampaignOrigin.SHORTAGE_FORECAST,
                true, BloodType.A_POS, null, "URGENT_NEED", TEMPLATE.version(), 14, LocalDate.parse("2027-01-18"),
                Audience.pending(draft.audience().requestId()), NOW, null, null, null, null, null, 1));
        assertThat(written).singleElement().satisfies(message -> assertThat(message.payload())
                .isEqualTo(payload(draft.audience().requestId(), "COUNT", "A_POS", null)));
    }

    @Test
    void aForecastAndAStockAlertOfTheSameTypeDoNotBlockEachOther() {
        CampaignAutomation automation = automation(OFF);

        assertThat(automation.stockCritical(BloodType.A_POS, BANK, false)).isEqualTo(Draft.CREATED);
        assertThat(automation.shortagePredicted(BloodType.A_POS, LocalDate.parse("2027-01-18"), false))
                .isEqualTo(Draft.CREATED);
        assertThat(automation.shortagePredicted(BloodType.A_POS, LocalDate.parse("2027-01-25"), false))
                .isEqualTo(Draft.ALREADY_OPEN);

        assertThat(store.all()).hasSize(2);
    }

    // --- the number ------------------------------------------------------------------------------------------------

    @Test
    void theNumberMakesTheDraftReady() {
        CampaignAutomation automation = automation(OFF);
        Campaign draft = born(automation.stockCritical(BloodType.O_NEG, BANK, false));
        now = NOW.plusSeconds(3);

        automation.counted(draft.audience().requestId(), 42);

        assertThat(store.find(draft.id())).contains(draft.counted(draft.audience().requestId(), 42, now));
        assertThat(store.find(draft.id()).orElseThrow().status()).isEqualTo(CampaignStatus.READY);
    }

    @Test
    void anAnswerNobodyWaitsForAndARepeatedOneChangeNothing() {
        CampaignAutomation automation = automation(ON);
        Campaign draft = born(automation.stockCritical(BloodType.O_NEG, BANK, false));

        automation.counted(UUID.randomUUID(), 42);
        assertThat(store.find(draft.id())).contains(draft);

        automation.counted(draft.audience().requestId(), 42);
        Campaign afterTheFirst = store.find(draft.id()).orElseThrow();
        int messages = written.size();
        automation.counted(draft.audience().requestId(), 7);

        assertThat(afterTheFirst.status()).isNotEqualTo(CampaignStatus.DRAFT);
        assertThat(store.find(draft.id())).contains(afterTheFirst);
        assertThat(written).hasSize(messages);
    }

    // --- launching alone -------------------------------------------------------------------------------------------

    @Test
    void byDefaultNothingIsLaunchedAlone() {
        CampaignAutomation automation = automation(OFF);
        Campaign draft = born(automation.stockCritical(BloodType.O_NEG, BANK, false));

        automation.counted(draft.audience().requestId(), 42);

        assertThat(store.find(draft.id()).orElseThrow().status()).isEqualTo(CampaignStatus.READY);
        assertThat(written).extracting(OutboxMessage::eventType).containsExactly("donors.resolve-audience");
    }

    @Test
    void whenItIsTurnedOn_anAutomaticCampaignWithinTheLimitIsLaunchedWhenItsNumberArrives() {
        CampaignAutomation automation = automation(ON);
        Campaign draft = born(automation.stockCritical(BloodType.O_NEG, BANK, false));
        now = NOW.plusSeconds(3);

        automation.counted(draft.audience().requestId(), 200);

        Campaign active = store.find(draft.id()).orElseThrow();
        assertThat(active.status()).isEqualTo(CampaignStatus.ACTIVE);
        assertThat(active.launchedAt()).isEqualTo(now);
        assertThat(active.closesAt()).isEqualTo(now.plus(Duration.ofDays(14)));
        assertThat(active.version()).isEqualTo(3);
        assertThat(written).extracting(OutboxMessage::eventType).containsExactly("donors.resolve-audience",
                "campaigns.campaign.launched", "donors.resolve-audience");
        assertThat(written.get(2).payload())
                .isEqualTo(payload(active.audience().requestId(), "LAUNCH", "O_NEG", BANK));
        assertThat(written.get(1).aggregateVersion()).isEqualTo(3);
    }

    @Test
    void whenItIsTurnedOn_oneDonorOverTheLimitLeavesItReadyForAPerson() {
        CampaignAutomation automation = automation(ON);
        Campaign draft = born(automation.shortagePredicted(BloodType.O_NEG, LocalDate.parse("2027-01-18"), false));

        automation.counted(draft.audience().requestId(), 201);

        assertThat(store.find(draft.id()).orElseThrow().status()).isEqualTo(CampaignStatus.READY);
        assertThat(written).extracting(OutboxMessage::eventType).containsExactly("donors.resolve-audience");
    }

    @Test
    void whenItIsTurnedOn_theLimitIsTheConfiguredOne() {
        CampaignAutomation automation = automation(new CampaignSettings(true, 10, Duration.ofDays(7)));
        Campaign atTheLimit = born(automation.stockCritical(BloodType.O_NEG, BANK, false));
        Campaign over = born(automation.stockCritical(BloodType.O_POS, BANK, false));

        automation.counted(atTheLimit.audience().requestId(), 10);
        automation.counted(over.audience().requestId(), 11);

        assertThat(store.all()).extracting(Campaign::status)
                .containsExactly(CampaignStatus.ACTIVE, CampaignStatus.READY);
    }

    @Test
    void aDemoCampaignIsNeverLaunchedAlone() {
        CampaignAutomation automation = automation(ON);
        Campaign fromStock = born(automation.stockCritical(BloodType.O_NEG, BANK, true));
        Campaign fromForecast = born(automation.shortagePredicted(BloodType.A_POS, LocalDate.parse("2027-01-18"), true));

        automation.counted(fromStock.audience().requestId(), 5);
        automation.counted(fromForecast.audience().requestId(), 5);

        assertThat(store.all()).extracting(Campaign::status)
                .containsExactly(CampaignStatus.READY, CampaignStatus.READY);
        assertThat(written).extracting(OutboxMessage::eventType)
                .containsExactly("donors.resolve-audience", "donors.resolve-audience");
    }

    @Test
    void withNobodyToInviteNothingIsLaunched() {
        CampaignAutomation automation = automation(ON);
        Campaign draft = born(automation.stockCritical(BloodType.O_NEG, BANK, false));

        automation.counted(draft.audience().requestId(), 0);

        assertThat(store.all().get(0).status()).isEqualTo(CampaignStatus.READY);
        assertThat(written).hasSize(1);
    }

    @Test
    void aCampaignMadeByHandIsLaunchedByHand() {
        CampaignAutomation automation = automation(ON);
        Campaign manual = draft(BloodType.O_NEG, BANK);
        store.insert(manual);

        automation.counted(manual.audience().requestId(), 5);

        assertThat(store.find(manual.id()).orElseThrow().status()).isEqualTo(CampaignStatus.READY);
        assertThat(written).isEmpty();
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    /** The draft an alert has just created. */
    private Campaign born(Draft outcome) {
        assertThat(outcome).isEqualTo(Draft.CREATED);
        assertThat(store.all()).isNotEmpty();
        return store.all().get(store.all().size() - 1);
    }

    private CampaignAutomation automation(CampaignSettings settings) {
        Outbox outbox = message -> {
            written.add(message);
            return UUID.randomUUID();
        };
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now;
            }
        };
        return new CampaignAutomation(store, outbox, new SameThread(), settings, clock);
    }

    private static Map<String, Object> payload(UUID audienceId, String mode, String bloodType, UUID pointId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("audienceId", audienceId.toString());
        payload.put("mode", mode);
        payload.put("bloodType", bloodType);
        payload.put("pointId", pointId == null ? null : pointId.toString());
        return payload;
    }

    private static Campaign draft(BloodType type, UUID pointId) {
        return Campaign.draft(UUID.randomUUID(), CampaignOrigin.MANUAL, false,
                new Definition(type, pointId, TEMPLATE, 14), null, UUID.randomUUID(), NOW.minus(Duration.ofDays(60)));
    }

    private static Campaign closed(BloodType type, UUID pointId, Instant closedAt) {
        Campaign draft = draft(type, pointId);
        return draft.counted(draft.audience().requestId(), 9, draft.createdAt())
                .launch(TEMPLATE, UUID.randomUUID(), draft.createdAt()).close(CloseReason.EXPIRED, closedAt);
    }

    private static final class SameThread implements ec.yawar.campaigns.application.port.UnitOfWork {
        @Override
        public <T> T run(java.util.function.Supplier<T> work) {
            return work.get();
        }
    }

    /** The campaigns in memory, with the two rules the real store takes from the database. */
    private static final class FakeStore implements CampaignStore {
        private final Map<UUID, Campaign> campaigns = new LinkedHashMap<>();

        List<Campaign> all() {
            return List.copyOf(campaigns.values());
        }

        @Override
        public void insert(Campaign campaign) {
            if (campaign.status().open() && findOpen(campaign.bloodType(), campaign.pointId()).isPresent()) {
                throw new CampaignAlreadyOpenException(campaign.bloodType(), campaign.pointId());
            }
            campaigns.put(campaign.id(), campaign);
        }

        @Override
        public void update(Campaign campaign) {
            Campaign stored = campaigns.get(campaign.id());
            if (stored == null || stored.version() != campaign.version() - 1) {
                throw new StaleCampaignException(campaign.id());
            }
            campaigns.put(campaign.id(), campaign);
        }

        @Override
        public Optional<Campaign> find(UUID id) {
            return Optional.ofNullable(campaigns.get(id));
        }

        @Override
        public Optional<Campaign> findOpen(BloodType bloodType, UUID pointId) {
            return campaigns.values().stream().filter(c -> c.status().open() && c.bloodType() == bloodType
                    && Objects.equals(c.pointId(), pointId)).findFirst();
        }

        @Override
        public Optional<Campaign> findByAudienceRequest(UUID requestId) {
            return campaigns.values().stream().filter(c -> requestId.equals(c.audience().requestId())).findFirst();
        }

        @Override
        public Optional<Instant> lastEndedAt(BloodType bloodType, UUID pointId) {
            return campaigns.values().stream().filter(c -> c.bloodType() == bloodType
                            && Objects.equals(c.pointId(), pointId))
                    .map(c -> c.closedAt() != null ? c.closedAt() : c.cancelledAt()).filter(Objects::nonNull)
                    .max(Comparator.naturalOrder());
        }

        @Override
        public Page search(Filter filter, int page, int size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Campaign> expired(Instant now, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Campaign> cancelledAfterLaunch(Instant since, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<UUID> endedWithContacts(Instant notAfter, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void contactsErased(UUID id, Instant at) {
            throw new UnsupportedOperationException();
        }
    }
}
