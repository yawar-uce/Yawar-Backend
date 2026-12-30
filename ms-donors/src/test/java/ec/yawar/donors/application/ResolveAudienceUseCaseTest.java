package ec.yawar.donors.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.donors.application.ResolveAudienceUseCase.Counted;
import ec.yawar.donors.application.ResolveAudienceUseCase.Mode;
import ec.yawar.donors.application.ResolveAudienceUseCase.Outcome;
import ec.yawar.donors.application.ResolveAudienceUseCase.PageOfDonors;
import ec.yawar.donors.application.port.AudienceCandidates;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The answer to {@code donors.resolve-audience}: a number, or the ids in pages of 200, read in pages of 500 so that an
 * audience of any size is never in memory at once. The donors live in a fake port that keeps a log of what happens.
 */
class ResolveAudienceUseCaseTest {

    private static final BloodType TYPE = BloodType.AB_NEGATIVE;
    private static final UUID COMMAND = UUID.randomUUID();
    private static final UUID AUDIENCE = UUID.randomUUID();
    private static final UUID POINT = UUID.randomUUID();

    private final List<String> log = new ArrayList<>();
    private final FakeCandidates candidates = new FakeCandidates();
    private final List<OutboxMessage> written = new ArrayList<>();
    private final Outbox outbox = message -> {
        written.add(message);
        log.add("answer");
        return UUID.randomUUID();
    };
    private final ResolveAudienceUseCase useCase = new ResolveAudienceUseCase(candidates, outbox);

    /** Donors of the type, in id order, served in pages; other rows are counted as read but never returned. */
    private final class FakeCandidates implements AudienceCandidates {

        final List<UUID> donors = new ArrayList<>();
        final List<Integer> limits = new ArrayList<>();
        int unreadablePerPage;
        /** Applied before the given read (0 = first): lets the audience change while it is read. */
        int changeBeforeRead = -1;
        Runnable change = () -> { };
        int largestPage;
        UUID askedPoint = UUID.randomUUID();
        BloodType askedType;

        void add(int count) {
            Stream.generate(UUID::randomUUID).limit(count).forEach(donors::add);
            donors.sort(null);
        }

        @Override
        public Page next(BloodType type, UUID pointId, UUID after, int limit) {
            if (limits.size() == changeBeforeRead) {
                change.run();
            }
            log.add("read");
            limits.add(limit);
            askedType = type;
            askedPoint = pointId;
            List<UUID> rest = after == null ? donors : donors.stream().filter(d -> d.compareTo(after) > 0).toList();
            List<UUID> page = List.copyOf(rest.subList(0, Math.min(limit, rest.size())));
            largestPage = Math.max(largestPage, page.size());
            return new Page(page, page.isEmpty() ? null : page.getLast(), page.size() == limit, unreadablePerPage);
        }
    }

    @Test
    void aCountAnswersTheNumberAndNothingElse() {
        candidates.add(1234);

        Outcome outcome = useCase.execute(COMMAND, AUDIENCE, Mode.COUNT, TYPE, POINT);

        assertThat(outcome).isEqualTo(new Outcome(1234, 1, 0));
        assertThat(written).singleElement().satisfies(message -> {
            assertThat(message.exchange()).isEqualTo("yawar.commands");
            assertThat(message.routingKey()).isEqualTo("campaigns.audience-resolved");
            assertThat(message.eventType()).isEqualTo("campaigns.audience-resolved");
            assertThat(message.aggregateType()).isEqualTo("audience");
            assertThat(message.aggregateId()).isEqualTo(AUDIENCE.toString());
            assertThat(message.causationId()).isEqualTo(COMMAND.toString());
            assertThat(message.payload()).isEqualTo(new Counted(AUDIENCE, Mode.COUNT, 1234));
        });
        assertThat(candidates.askedType).isEqualTo(TYPE);
        assertThat(candidates.askedPoint).isEqualTo(POINT);
    }

    @Test
    void aCountOfNobodyAnswersZero() {
        Outcome outcome = useCase.execute(COMMAND, AUDIENCE, Mode.COUNT, TYPE, null);

        assertThat(outcome.total()).isZero();
        assertThat(written).singleElement()
                .satisfies(m -> assertThat(m.payload()).isEqualTo(new Counted(AUDIENCE, Mode.COUNT, 0)));
        assertThat(candidates.askedPoint).isNull();
    }

    @Test
    void aLaunchAnswersEveryDonorOnceInPagesOfTwoHundred() {
        candidates.add(450);

        Outcome outcome = useCase.execute(COMMAND, AUDIENCE, Mode.LAUNCH, TYPE, POINT);

        assertThat(outcome).isEqualTo(new Outcome(450, 3, 0));
        List<PageOfDonors> pages = pages();
        assertThat(pages).extracting(PageOfDonors::page).containsExactly(0, 1, 2);
        assertThat(pages).extracting(p -> p.donorIds().size()).containsExactly(200, 200, 50);
        assertThat(pages).allSatisfy(page -> {
            assertThat(page.audienceId()).isEqualTo(AUDIENCE);
            assertThat(page.mode()).isEqualTo(Mode.LAUNCH);
            assertThat(page.total()).isEqualTo(450);
            assertThat(page.pages()).isEqualTo(3);
        });
        assertThat(pages.stream().flatMap(p -> p.donorIds().stream()).toList())
                .containsExactlyElementsOf(candidates.donors);
        // A page holds donor ids: it names no cause, so nothing ties it to the launch that asked (the privacy rule of
        // docs/asyncapi/ms-campaigns.yaml). Its version is the page number plus 1.
        assertThat(written).allSatisfy(m -> assertThat(m.causationId()).isNull());
        assertThat(written).extracting(m -> m.aggregateVersion()).containsExactly(1L, 2L, 3L);
    }

    @Test
    void aLaunchWithExactlyOnePageDoesNotAddAnEmptyOne() {
        candidates.add(200);

        useCase.execute(COMMAND, AUDIENCE, Mode.LAUNCH, TYPE, POINT);

        assertThat(pages()).singleElement().satisfies(page -> {
            assertThat(page.donorIds()).hasSize(200);
            assertThat(page.pages()).isEqualTo(1);
        });
    }

    @Test
    void aLaunchWithNobodyAnswersOnePageWithoutIds() {
        Outcome outcome = useCase.execute(COMMAND, AUDIENCE, Mode.LAUNCH, TYPE, POINT);

        assertThat(outcome).isEqualTo(new Outcome(0, 1, 0));
        assertThat(pages()).containsExactly(new PageOfDonors(AUDIENCE, Mode.LAUNCH, 0, 0, 1, List.of()));
    }

    @Test
    void fiveThousandDonorsAreReadInPagesOfFiveHundredAndAnsweredWhileTheyAreRead() {
        candidates.add(5000);

        Outcome outcome = useCase.execute(COMMAND, AUDIENCE, Mode.LAUNCH, TYPE, POINT);

        assertThat(outcome).isEqualTo(new Outcome(5000, 25, 0));
        assertThat(candidates.limits).isNotEmpty().containsOnly(AudienceCandidates.PAGE_SIZE);
        assertThat(candidates.largestPage).isEqualTo(500);
        assertThat(pages()).allSatisfy(p -> assertThat(p.donorIds()).hasSizeLessThanOrEqualTo(200));
        assertThat(new HashSet<>(pages().stream().flatMap(p -> p.donorIds().stream()).toList())).hasSize(5000);
        // The first answer is written long before the last rows are read: the ids are never all in memory.
        assertThat(log.indexOf("answer")).isLessThan(log.lastIndexOf("read") - 5);
        assertThat(log.subList(log.indexOf("answer"), log.size()).stream().filter("read"::equals).count())
                .isGreaterThanOrEqualTo(9);
    }

    @Test
    void theRowsThatCouldNotBeDecryptedAreReportedOnceAlsoInALaunch() {
        candidates.add(700);
        candidates.unreadablePerPage = 2;

        Outcome count = useCase.execute(COMMAND, AUDIENCE, Mode.COUNT, TYPE, POINT);
        Outcome launch = useCase.execute(COMMAND, AUDIENCE, Mode.LAUNCH, TYPE, POINT);

        // 700 donors are two pages of 500 rows: two unreadable rows in each.
        assertThat(count.unreadable()).isEqualTo(4);
        assertThat(launch.unreadable()).isEqualTo(4);
    }

    @Test
    void aLaunchWhoseAudienceChangesWhileItIsReadFailsSoThatItIsRetriedWhole() {
        candidates.add(700);
        // Reads 0 and 1 count; the donors change before the pages are read again.
        candidates.changeBeforeRead = 2;
        candidates.change = () -> candidates.donors.removeLast();

        assertThatThrownBy(() -> useCase.execute(COMMAND, AUDIENCE, Mode.LAUNCH, TYPE, POINT))
                .isInstanceOf(ResolveAudienceUseCase.AudienceChangedException.class)
                // Nothing of the audience in the text of the failure.
                .hasMessage(null);
    }

    @Test
    void noAnswerRepeatsTheBloodType() {
        candidates.add(3);

        useCase.execute(COMMAND, AUDIENCE, Mode.COUNT, TYPE, POINT);
        useCase.execute(COMMAND, AUDIENCE, Mode.LAUNCH, TYPE, POINT);

        JsonMapper json = JsonMapper.builder().build();
        assertThat(written).hasSize(2).allSatisfy(message -> {
            String wire = json.writeValueAsString(message);
            assertThat(wire).doesNotContain("AB_NEG", "AB-", "bloodType", "type\":\"AB");
        });
        assertThat(json.writeValueAsString(written.getFirst().payload()))
                .isEqualTo("{\"audienceId\":\"" + AUDIENCE + "\",\"mode\":\"COUNT\",\"total\":3}");
        assertThat(json.readTree(json.writeValueAsString(written.getLast().payload())).propertyNames())
                .containsExactlyInAnyOrder("audienceId", "mode", "total", "page", "pages", "donorIds");
    }

    private List<PageOfDonors> pages() {
        return written.stream().map(m -> (PageOfDonors) m.payload()).toList();
    }
}
