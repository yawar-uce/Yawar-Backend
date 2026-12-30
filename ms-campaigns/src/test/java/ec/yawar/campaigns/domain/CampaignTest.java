package ec.yawar.campaigns.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ec.yawar.campaigns.domain.Campaign.Definition;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The life of a campaign: DRAFT → READY → ACTIVE → CLOSED, and CANCELLED from any of the first three. */
class CampaignTest {

    private static final Instant NOW = Instant.parse("2027-01-11T14:00:00Z");
    private static final CampaignTemplate TEMPLATE =
            new CampaignTemplate("URGENT_NEED", 3, "Necesidad urgente", "Asunto", "Cuerpo");
    private static final UUID ID = UUID.randomUUID();
    private static final UUID POINT = UUID.randomUUID();
    private static final UUID QUESTION = UUID.randomUUID();
    private static final UUID LAUNCH_QUESTION = UUID.randomUUID();

    // --- birth ---------------------------------------------------------------------------------------------------

    @Test
    void aCampaignIsBornDraftWaitingForItsNumber() {
        Campaign campaign = Campaign.draft(ID, CampaignOrigin.STOCK_ALERT, false,
                new Definition(BloodType.O_NEG, POINT, TEMPLATE, 14), null, QUESTION, NOW);

        assertThat(campaign).isEqualTo(new Campaign(ID, CampaignStatus.DRAFT, CampaignOrigin.STOCK_ALERT, false,
                BloodType.O_NEG, POINT, "URGENT_NEED", 3, 14, null, Audience.pending(QUESTION), NOW, null, null, null,
                null, null, 1));
    }

    @Test
    void aForecastCampaignKeepsItsWeekAndItsDemoMark() {
        Campaign campaign = Campaign.draft(ID, CampaignOrigin.SHORTAGE_FORECAST, true,
                new Definition(BloodType.A_POS, null, TEMPLATE, 14), LocalDate.parse("2027-01-18"), QUESTION, NOW);

        assertThat(campaign.status()).isEqualTo(CampaignStatus.DRAFT);
        assertThat(campaign.forecastWeek()).isEqualTo(LocalDate.parse("2027-01-18"));
        assertThat(campaign.demo()).isTrue();
        assertThat(campaign.pointId()).isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 61})
    void theDurationIsBetweenOneAndSixtyDays(int days) {
        assertThatThrownBy(() -> Campaign.draft(ID, CampaignOrigin.MANUAL, false,
                new Definition(BloodType.O_NEG, POINT, TEMPLATE, days), null, QUESTION, NOW))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("durationDays");
    }

    @Test
    void oneAndSixtyDaysAreAccepted() {
        assertThat(draft(1).durationDays()).isEqualTo(1);
        assertThat(draft(60).durationDays()).isEqualTo(60);
    }

    // --- the number ----------------------------------------------------------------------------------------------

    @Test
    void theNumberMakesItReady() {
        Campaign ready = draft().counted(QUESTION, 42, NOW.plusSeconds(3));

        assertThat(ready.status()).isEqualTo(CampaignStatus.READY);
        assertThat(ready.audience()).isEqualTo(Audience.counted(42, NOW.plusSeconds(3)));
        assertThat(ready.version()).isEqualTo(2);
    }

    @Test
    void zeroIsANumberToo() {
        Campaign ready = draft().counted(QUESTION, 0, NOW);

        assertThat(ready.status()).isEqualTo(CampaignStatus.READY);
        assertThat(ready.audience().total()).isZero();
    }

    @Test
    void theAnswerToAnotherQuestionIsIgnored() {
        Campaign draft = draft();

        assertThat(draft.status()).isEqualTo(CampaignStatus.DRAFT);
        assertThat(draft.counted(UUID.randomUUID(), 42, NOW)).isSameAs(draft);
    }

    @Test
    void aSecondAnswerToTheSameQuestionChangesNothing() {
        Campaign ready = ready(42);

        assertThat(ready.status()).isEqualTo(CampaignStatus.READY);
        assertThat(ready.counted(QUESTION, 7, NOW.plusSeconds(60))).isSameAs(ready);
    }

    @Test
    void anAnswerThatArrivesAfterTheCancellationIsIgnored() {
        Campaign cancelled = draft().cancel(NOW);

        assertThat(cancelled.status()).isEqualTo(CampaignStatus.CANCELLED);
        assertThat(cancelled.counted(QUESTION, 42, NOW)).isSameAs(cancelled);
    }

    @Test
    void askingAgainTakesAReadyCampaignBackToDraft() {
        UUID again = UUID.randomUUID();

        Campaign recounting = ready(42).recount(again);

        assertThat(recounting.status()).isEqualTo(CampaignStatus.DRAFT);
        assertThat(recounting.audience()).isEqualTo(Audience.pending(again));
        assertThat(recounting.version()).isEqualTo(3);
        // The answer to the first question, late: not the number of this question.
        assertThat(recounting.counted(QUESTION, 42, NOW)).isSameAs(recounting);
        assertThat(recounting.counted(again, 40, NOW).audience().total()).isEqualTo(40);
    }

    @Test
    void theNumberOfALaunchedOrFinishedCampaignCannotBeAskedAgain() {
        assertTransitionRefused(() -> active().recount(UUID.randomUUID()), CampaignStatus.ACTIVE, CampaignStatus.DRAFT);
        assertTransitionRefused(() -> active().close(CloseReason.MANUAL, NOW).recount(UUID.randomUUID()),
                CampaignStatus.CLOSED, CampaignStatus.DRAFT);
        assertTransitionRefused(() -> draft().cancel(NOW).recount(UUID.randomUUID()),
                CampaignStatus.CANCELLED, CampaignStatus.DRAFT);
    }

    // --- edit ----------------------------------------------------------------------------------------------------

    @Test
    void anEditChangesTheDefinitionAndAsksForTheNumberAgain() {
        UUID again = UUID.randomUUID();
        UUID otherPoint = UUID.randomUUID();
        CampaignTemplate other = new CampaignTemplate("REGULAR_INVITATION", 2, "Invitación", "Asunto", "Cuerpo");

        Campaign edited = ready(42).edit(new Definition(BloodType.B_POS, otherPoint, other, 30), again);

        assertThat(edited.status()).isEqualTo(CampaignStatus.DRAFT);
        assertThat(edited.bloodType()).isEqualTo(BloodType.B_POS);
        assertThat(edited.pointId()).isEqualTo(otherPoint);
        assertThat(edited.templateId()).isEqualTo("REGULAR_INVITATION");
        assertThat(edited.templateVersion()).isEqualTo(2);
        assertThat(edited.durationDays()).isEqualTo(30);
        assertThat(edited.audience()).isEqualTo(Audience.pending(again));
        assertThat(edited.version()).isEqualTo(3);
        assertThat(edited.id()).isEqualTo(ID);
        assertThat(edited.origin()).isEqualTo(CampaignOrigin.MANUAL);
        assertThat(edited.createdAt()).isEqualTo(NOW);
    }

    @Test
    void anEditThatKeepsTheTypeAndThePointKeepsTheNumber() {
        CampaignTemplate other = new CampaignTemplate("COMMUNITY_INVITATION", 2, "Invitación", "Asunto", "Cuerpo");
        Campaign ready = ready(42);

        Campaign edited = ready.edit(new Definition(BloodType.O_NEG, POINT, other, 30), UUID.randomUUID());

        // The same donors would be found: nothing is asked again.
        assertThat(edited.status()).isEqualTo(CampaignStatus.READY);
        assertThat(edited.audience()).isEqualTo(ready.audience());
        assertThat(edited.templateId()).isEqualTo("COMMUNITY_INVITATION");
        assertThat(edited.templateVersion()).isEqualTo(2);
        assertThat(edited.durationDays()).isEqualTo(30);
        assertThat(edited.version()).isEqualTo(3);
    }

    @Test
    void anEditedDraftKeepsWaitingForTheSameQuestion() {
        CampaignTemplate other = new CampaignTemplate("COMMUNITY_INVITATION", 2, "Invitación", "Asunto", "Cuerpo");

        Campaign edited = draft().edit(new Definition(BloodType.O_NEG, POINT, other, 30), UUID.randomUUID());

        assertThat(edited.status()).isEqualTo(CampaignStatus.DRAFT);
        assertThat(edited.audience()).isEqualTo(Audience.pending(QUESTION));
        assertThat(edited.durationDays()).isEqualTo(30);
        assertThat(edited.version()).isEqualTo(2);
    }

    @Test
    void fromOnePointToEveryPointIsAnotherAudience() {
        UUID again = UUID.randomUUID();

        Campaign edited = ready(42).edit(new Definition(BloodType.O_NEG, null, TEMPLATE, 14), again);

        assertThat(edited.status()).isEqualTo(CampaignStatus.DRAFT);
        assertThat(edited.pointId()).isNull();
        assertThat(edited.audience()).isEqualTo(Audience.pending(again));
    }

    @Test
    void askingForTheNumberWhileItIsPendingChangesNothing() {
        Campaign draft = draft();

        assertThat(draft.status()).isEqualTo(CampaignStatus.DRAFT);
        assertThat(draft.recount(UUID.randomUUID())).isSameAs(draft);
    }

    @Test
    void anEditKeepsTheRuleOfTheDuration() {
        assertThatThrownBy(() -> draft().edit(new Definition(BloodType.O_NEG, POINT, TEMPLATE, 61), QUESTION))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("durationDays");
    }

    @Test
    void aLaunchedOrFinishedCampaignCannotBeEdited() {
        Definition definition = new Definition(BloodType.O_NEG, POINT, TEMPLATE, 14);

        assertTransitionRefused(() -> active().edit(definition, QUESTION), CampaignStatus.ACTIVE, CampaignStatus.DRAFT);
        assertTransitionRefused(() -> active().close(CloseReason.MANUAL, NOW).edit(definition, QUESTION),
                CampaignStatus.CLOSED, CampaignStatus.DRAFT);
        assertTransitionRefused(() -> draft().cancel(NOW).edit(definition, QUESTION),
                CampaignStatus.CANCELLED, CampaignStatus.DRAFT);
    }

    // --- launch --------------------------------------------------------------------------------------------------

    @Test
    void theLaunchMakesItActiveUntilItsLastDay() {
        Instant launch = NOW.plus(Duration.ofHours(1));
        CampaignTemplate newer = new CampaignTemplate("URGENT_NEED", 4, "Necesidad urgente", "Asunto", "Cuerpo");

        Campaign active = ready(42).launch(newer, LAUNCH_QUESTION, launch);

        assertThat(active.status()).isEqualTo(CampaignStatus.ACTIVE);
        assertThat(active.launchedAt()).isEqualTo(launch);
        assertThat(active.closesAt()).isEqualTo(launch.plus(Duration.ofDays(14)));
        // The text that goes out is the one of the launch.
        assertThat(active.templateVersion()).isEqualTo(4);
        assertThat(active.version()).isEqualTo(3);
        // The number it was counted with, and the question the launch asks: who they are.
        assertThat(active.audience())
                .isEqualTo(new Audience(Audience.Status.COUNTED, 42, NOW, LAUNCH_QUESTION));
        // The answer to the count, late, and a number sent to the question of the launch change nothing.
        assertThat(active.counted(QUESTION, 7, launch)).isSameAs(active);
        assertThat(active.counted(LAUNCH_QUESTION, 7, launch)).isSameAs(active);
    }

    @Test
    void aDraftCannotBeLaunched() {
        assertTransitionRefused(() -> draft().launch(TEMPLATE, LAUNCH_QUESTION, NOW), CampaignStatus.DRAFT, CampaignStatus.ACTIVE);
    }

    @Test
    void aCampaignIsLaunchedOnce() {
        assertTransitionRefused(() -> active().launch(TEMPLATE, LAUNCH_QUESTION, NOW), CampaignStatus.ACTIVE, CampaignStatus.ACTIVE);
        assertTransitionRefused(() -> active().close(CloseReason.MANUAL, NOW).launch(TEMPLATE, LAUNCH_QUESTION, NOW),
                CampaignStatus.CLOSED, CampaignStatus.ACTIVE);
        assertTransitionRefused(() -> ready(42).cancel(NOW).launch(TEMPLATE, LAUNCH_QUESTION, NOW),
                CampaignStatus.CANCELLED, CampaignStatus.ACTIVE);
    }

    @Test
    void withNobodyToInviteItCannotBeLaunched() {
        assertThatThrownBy(() -> ready(0).launch(TEMPLATE, LAUNCH_QUESTION, NOW))
                .isInstanceOf(CampaignWithoutRecipientsException.class);
    }

    // --- cancel --------------------------------------------------------------------------------------------------

    @Test
    void aCampaignIsCancelledFromAnyOfItsOpenStates() {
        for (Campaign open : new Campaign[] {draft(), ready(42), active()}) {
            Campaign cancelled = open.cancel(NOW.plusSeconds(90));

            assertThat(cancelled.status()).isEqualTo(CampaignStatus.CANCELLED);
            assertThat(cancelled.cancelledAt()).isEqualTo(NOW.plusSeconds(90));
            assertThat(cancelled.closeReason()).isNull();
            assertThat(cancelled.closedAt()).isNull();
            assertThat(cancelled.version()).isEqualTo(open.version() + 1);
        }
    }

    @Test
    void aFinishedCampaignCannotBeCancelled() {
        assertTransitionRefused(() -> active().close(CloseReason.EXPIRED, NOW).cancel(NOW),
                CampaignStatus.CLOSED, CampaignStatus.CANCELLED);
        assertTransitionRefused(() -> draft().cancel(NOW).cancel(NOW),
                CampaignStatus.CANCELLED, CampaignStatus.CANCELLED);
    }

    // --- close ---------------------------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"MANUAL", "EXPIRED", "NO_RECIPIENTS"})
    void anActiveCampaignClosesAndSaysWhy(String reason) {
        Campaign active = active();

        Campaign closed = active.close(CloseReason.valueOf(reason), NOW.plusSeconds(10));

        assertThat(closed.status()).isEqualTo(CampaignStatus.CLOSED);
        assertThat(closed.closeReason()).isEqualTo(CloseReason.valueOf(reason));
        assertThat(closed.closedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(closed.cancelledAt()).isNull();
        assertThat(closed.version()).isEqualTo(active.version() + 1);
    }

    @Test
    void onlyAnActiveCampaignCloses() {
        assertTransitionRefused(() -> draft().close(CloseReason.MANUAL, NOW), CampaignStatus.DRAFT, CampaignStatus.CLOSED);
        assertTransitionRefused(() -> ready(42).close(CloseReason.MANUAL, NOW),
                CampaignStatus.READY, CampaignStatus.CLOSED);
        assertTransitionRefused(() -> active().close(CloseReason.MANUAL, NOW).close(CloseReason.MANUAL, NOW),
                CampaignStatus.CLOSED, CampaignStatus.CLOSED);
        assertTransitionRefused(() -> draft().cancel(NOW).close(CloseReason.MANUAL, NOW),
                CampaignStatus.CANCELLED, CampaignStatus.CLOSED);
    }

    @Test
    void anActiveCampaignExpiresWhenItsLastDayHasPassed() {
        Campaign active = active();
        Instant closesAt = NOW.plus(Duration.ofDays(14));

        assertThat(active.closesAt()).isEqualTo(closesAt);
        assertThat(active.expired(closesAt.minusMillis(1))).isFalse();
        assertThat(active.expired(closesAt)).isTrue();
        assertThat(active.expired(closesAt.plusSeconds(1))).isTrue();
    }

    @Test
    void onlyAnActiveCampaignExpires() {
        Instant farAway = NOW.plus(Duration.ofDays(400));

        assertThat(draft().expired(farAway)).isFalse();
        assertThat(ready(42).expired(farAway)).isFalse();
        assertThat(active().close(CloseReason.MANUAL, NOW).expired(farAway)).isFalse();
        assertThat(active().cancel(NOW).expired(farAway)).isFalse();
        // And the active one does, so the four lines above say something.
        assertThat(active().expired(farAway)).isTrue();
    }

    @Test
    void openIsDraftReadyOrActive() {
        assertThat(CampaignStatus.values()).filteredOn(CampaignStatus::open)
                .containsExactly(CampaignStatus.DRAFT, CampaignStatus.READY, CampaignStatus.ACTIVE);
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    private static Campaign draft() {
        return draft(14);
    }

    private static Campaign draft(int days) {
        return Campaign.draft(ID, CampaignOrigin.MANUAL, false, new Definition(BloodType.O_NEG, POINT, TEMPLATE, days),
                null, QUESTION, NOW);
    }

    private static Campaign ready(int total) {
        return draft().counted(QUESTION, total, NOW);
    }

    private static Campaign active() {
        return ready(42).launch(TEMPLATE, LAUNCH_QUESTION, NOW);
    }

    private static void assertTransitionRefused(org.assertj.core.api.ThrowableAssert.ThrowingCallable change,
                                                CampaignStatus from, CampaignStatus to) {
        InvalidCampaignTransitionException refused =
                catchThrowableOfType(InvalidCampaignTransitionException.class, change);
        assertThat(refused).as("refused %s -> %s", from, to).isNotNull();
        assertThat(refused.from()).isEqualTo(from);
        assertThat(refused.to()).isEqualTo(to);
    }
}
