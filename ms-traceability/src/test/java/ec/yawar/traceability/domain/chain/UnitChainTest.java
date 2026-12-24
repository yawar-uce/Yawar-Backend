package ec.yawar.traceability.domain.chain;

import static ec.yawar.traceability.domain.chain.UnitChain.MissingLink.DISPATCH;
import static ec.yawar.traceability.domain.chain.UnitChain.MissingLink.DONATION;
import static ec.yawar.traceability.domain.chain.UnitChain.MissingLink.EXCURSION;
import static ec.yawar.traceability.domain.chain.UnitChain.MissingLink.REGISTRATION;
import static ec.yawar.traceability.domain.chain.UnitChain.MissingLink.REQUEST;
import static ec.yawar.traceability.domain.chain.UnitChain.MissingLink.RESERVATION;
import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.traceability.domain.chain.UnitChain.Reservation;
import ec.yawar.traceability.domain.chain.UnitChain.ReservationStatus;
import ec.yawar.traceability.domain.chain.UnitChain.State;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class UnitChainTest {

    private final Story story = new Story();
    private final UUID request = UUID.randomUUID();
    private final UUID reservation = UUID.randomUUID();
    private final UUID excursion = UUID.randomUUID();

    private Story delivered() {
        return story.donated().registered().requested(request, "quito-hcam").available()
                .excursion(excursion, story.fridge, false).reserved(reservation, request)
                .dispatched(reservation, request).delivered(reservation, request);
    }

    private UnitChain chain() {
        return UnitChain.of(story.unit, story.events);
    }

    // --- from the donation to the hospital ------------------------------------------------------------------------

    @Test
    void theWholeChainFromTheDonationToTheHospital() {
        UnitChain chain = UnitChain.of(delivered().unit, story.events);

        assertThat(chain.state()).isEqualTo(State.DELIVERED);
        assertThat(chain.stateReason()).isNull();
        assertThat(chain.complete()).isTrue();
        assertThat(chain.component()).isEqualTo("RBC");
        assertThat(chain.bloodType()).isEqualTo("O_NEG");
        assertThat(chain.bankId()).isEqualTo(story.bank);
        assertThat(chain.fridgeId()).isEqualTo(story.fridge);
        assertThat(chain.collectedAt()).isEqualTo(Story.START);
        assertThat(chain.expiresAt()).isAfter(Story.START);
        assertThat(chain.donation().donationId()).isEqualTo(story.donation);
        assertThat(chain.donation().donorId()).isEqualTo(story.donor);
        assertThat(chain.donation().pointId()).isEqualTo(story.bank);
        assertThat(chain.donation().appointmentId()).isNotNull();
        assertThat(chain.donation().donatedAt()).isEqualTo(Story.START);
        assertThat(chain.reservations()).containsExactly(new Reservation(reservation, request, "quito-hcam",
                ReservationStatus.DELIVERED, story.at("inventory.units.reserved"),
                story.at("inventory.dispatch.confirmed"), story.at("inventory.units.delivered"), null, null));
        assertThat(chain.current()).isEqualTo(chain.reservations().getFirst());
        assertThat(chain.destination()).isEqualTo(new UnitChain.Destination("quito-hcam", request, reservation,
                story.at("inventory.dispatch.confirmed"), story.at("inventory.units.delivered")));
        assertThat(chain.excursions()).singleElement().satisfies(e -> {
            assertThat(e.excursionId()).isEqualTo(excursion);
            assertThat(e.fridgeId()).isEqualTo(story.fridge);
            assertThat(e.fridgeLabel()).isEqualTo("Refrigerador 1");
            assertThat(e.startedAt()).isEqualTo(story.at("coldchain.excursion.started"));
            assertThat(e.endedAt()).isEqualTo(story.at("coldchain.excursion.closed"));
            assertThat(e.exceededAllowedTime()).isFalse();
            assertThat(e.minTemperature()).isEqualByComparingTo(new BigDecimal("6.2"));
            assertThat(e.maxTemperature()).isEqualByComparingTo(new BigDecimal("6.8"));
            assertThat(e.affectedUnit()).isFalse();
            assertThat(e.demo()).isFalse();
        });
        assertThat(chain.timeline()).containsExactlyElementsOf(story.events);
        assertThat(chain.lastEventAt()).isEqualTo(story.at("inventory.units.delivered"));
        assertThat(chain.links()).containsExactlyInAnyOrder(new Ref(Ref.Kind.DONATION, story.donation),
                new Ref(Ref.Kind.RESERVATION, reservation), new Ref(Ref.Kind.REQUEST, request));
        assertThat(chain.fridges()).containsExactly(new Ref(Ref.Kind.FRIDGE, story.fridge));
    }

    @Test
    void anyOrderOfArrivalGivesTheSameChain() {
        UUID first = UUID.randomUUID();
        story.donated().registered().requested(request, "quito-hcam").available().reserved(first, request)
                .excursion(excursion, story.fridge, true).blocked("COLD_CHAIN_EXCURSION", excursion, first)
                .released(first, request, "UNIT_BLOCKED", story.other).available().reserved(reservation, request)
                .dispatched(reservation, request).delivered(reservation, request);
        UnitChain expected = chain();
        assertThat(expected.state()).isEqualTo(State.DELIVERED);
        assertThat(expected.reservations()).hasSize(2);

        Random random = new Random(381);
        for (int i = 0; i < 500; i++) {
            List<ChainEvent> shuffled = new ArrayList<>(story.events);
            Collections.shuffle(shuffled, random);
            assertThat(UnitChain.of(story.unit, shuffled)).isEqualTo(expected);
        }
    }

    // --- state ----------------------------------------------------------------------------------------------------

    @Test
    void theStateFollowsTheUnitStepByStep() {
        assertThat(chain().state()).as("nothing known").isEqualTo(State.UNKNOWN);
        story.registered();
        assertThat(chain().state()).isEqualTo(State.QUARANTINE);
        assertThat(chain().stateReason()).as("the first quarantine has no reason").isNull();
        story.available();
        assertThat(chain().state()).isEqualTo(State.AVAILABLE);
        story.reserved(reservation, request);
        assertThat(chain().state()).isEqualTo(State.RESERVED);
        assertThat(chain().destination()).as("a reservation is no destination yet").isNull();
        story.dispatched(reservation, request);
        assertThat(chain().state()).isEqualTo(State.IN_TRANSIT);
        assertThat(chain().destination().deliveredAt()).isNull();
    }

    @Test
    void anOldVersionDoesNotReplaceANewerOneEvenWithALaterClock() {
        story.registered().skipAVersion().available().discarded("DAMAGED", null, null);
        story.add("inventory.unit.available", story.unit, 1, "unitId", story.unit, "fridgeId", UUID.randomUUID());

        assertThat(chain().state()).isEqualTo(State.DISCARDED);
        assertThat(chain().stateReason()).isEqualTo("DAMAGED");
        assertThat(chain().fridgeId()).isEqualTo(story.fridge);
    }

    @Test
    void anExpiredUnitIsDiscardedWithThatReason() {
        story.registered().available().expired();

        assertThat(chain().state()).isEqualTo(State.DISCARDED);
        assertThat(chain().stateReason()).isEqualTo("EXPIRED");
    }

    @Test
    void aUnitDiscardedOnItsWayKeepsWhereItWasGoing() {
        story.registered().requested(request, "quito-hcam").available().reserved(reservation, request)
                .dispatched(reservation, request).discarded("DAMAGED", null, reservation);

        assertThat(chain().state()).isEqualTo(State.DISCARDED);
        assertThat(chain().reservations()).extracting(Reservation::status).containsExactly(ReservationStatus.DISPATCHED);
        assertThat(chain().destination().hospitalCode()).isEqualTo("quito-hcam");
    }

    // --- reservations ---------------------------------------------------------------------------------------------

    @Test
    void aReleasedReservationIsNotTheDestination() {
        UUID secondRequest = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        story.donated().registered().available().requested(request, "quito-hcam").reserved(reservation, request)
                .released(reservation, request, "EXPIRED", story.unit, story.other);

        assertThat(chain().state()).isEqualTo(State.AVAILABLE);
        assertThat(chain().destination()).isNull();
        assertThat(chain().current()).isNull();

        story.requested(secondRequest, "guayaquil-hlv").reserved(second, secondRequest)
                .dispatched(second, secondRequest);

        assertThat(chain().destination().hospitalCode()).isEqualTo("guayaquil-hlv");
        assertThat(chain().current().reservationId()).isEqualTo(second);
        assertThat(chain().reservations()).extracting(Reservation::reservationId, Reservation::status,
                        Reservation::releaseReason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(reservation, ReservationStatus.RELEASED, "EXPIRED"),
                        org.assertj.core.groups.Tuple.tuple(second, ReservationStatus.DISPATCHED, null));
        assertThat(chain().complete()).isTrue();
    }

    @Test
    void theUnitThatWasTakenFromItsReservationIsInQuarantineAndNotReserved() {
        story.donated().registered().requested(request, "quito-hcam").available().reserved(reservation, request)
                .excursion(excursion, story.fridge, true).blocked("COLD_CHAIN_EXCURSION", excursion, reservation);

        assertThat(chain().state()).isEqualTo(State.QUARANTINE);
        assertThat(chain().stateReason()).isEqualTo("COLD_CHAIN_EXCURSION");
        assertThat(chain().reservations()).extracting(Reservation::status).containsExactly(ReservationStatus.RELEASED);

        story.released(reservation, request, "UNIT_BLOCKED", story.other);

        assertThat(chain().state()).as("the others went back to the stock, not this one").isEqualTo(State.QUARANTINE);
        assertThat(chain().excursions()).extracting(UnitChain.Excursion::affectedUnit).containsExactly(true);
        assertThat(chain().links()).contains(new Ref(Ref.Kind.EXCURSION, excursion));
    }

    @Test
    void theUnitThatDidNotComeBackFromAReservationIsUnknownUntilItsEventArrives() {
        story.registered().available().reserved(reservation, request)
                .released(reservation, request, "UNIT_BLOCKED", story.other);

        assertThat(chain().state()).isEqualTo(State.UNKNOWN);
    }

    // --- incomplete chains ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"appointments.donation.recorded,DONATION", "inventory.unit.registered,REGISTRATION",
            "inventory.units.reserved,RESERVATION", "distribution.request.created,REQUEST",
            "inventory.dispatch.confirmed,DISPATCH"})
    void aChainWithoutALinkSaysWhichOneIsMissing(String lost, UnitChain.MissingLink missing) {
        UnitChain chain = UnitChain.of(delivered().unit, story.without(lost));

        assertThat(chain.complete()).isFalse();
        assertThat(chain.missingLinks()).containsExactly(missing);
        assertThat(chain.state()).as("what is known still counts").isEqualTo(State.DELIVERED);
    }

    @Test
    void theExcursionThatBlockedTheUnitCanBeMissingToo() {
        story.donated().registered().available().blocked("COLD_CHAIN_EXCURSION", excursion, null);

        assertThat(chain().missingLinks()).containsExactly(EXCURSION);
        assertThat(chain().excursions()).singleElement().satisfies(e -> {
            assertThat(e.excursionId()).isEqualTo(excursion);
            assertThat(e.affectedUnit()).isTrue();
            assertThat(e.startedAt()).isNull();
        });
    }

    @Test
    void aUnitKnownOnlyByItsDeliveryIsNotLost() {
        story.delivered(reservation, request);

        assertThat(chain().missingLinks())
                .containsExactlyInAnyOrder(DONATION, REGISTRATION, RESERVATION, REQUEST, DISPATCH);
        assertThat(chain().donation()).isNull();
        assertThat(chain().destination().hospitalCode()).isNull();
        assertThat(chain().destination().requestId()).isEqualTo(request);
    }

    @Test
    void aReservationThatOnlyDistributionNamesHasAnUnknownStatus() {
        story.donated().registered().available().add("distribution.request.reserved", request, 2, "requestId", request,
                "hospitalCode", "quito-hcam", "reservationId", reservation, "unitIds", List.of(story.unit.toString()));

        assertThat(chain().reservations()).singleElement().satisfies(r -> {
            assertThat(r.status()).isEqualTo(ReservationStatus.UNKNOWN);
            assertThat(r.hospitalCode()).isEqualTo("quito-hcam");
        });
        assertThat(chain().missingLinks()).containsExactly(RESERVATION);
    }

    @Test
    void anEventThatOnlyNamesTheUnitIsInItsTimeline() {
        story.add("distribution.request.dispatched", request, 2, "requestId", request, "hospitalCode", "quito-hcam",
                "unitIds", List.of(story.unit.toString()));

        assertThat(chain().timeline()).isEqualTo(story.events);
        assertThat(chain().lastEventAt()).isEqualTo(Story.START);
    }

    // --- excursions of the fridge ---------------------------------------------------------------------------------

    @Test
    void onlyTheExcursionsWhileTheUnitWasInTheFridgeCount() {
        UUID elsewhere = UUID.randomUUID();
        story.registered().excursion(UUID.randomUUID(), story.fridge, false).available()
                .excursion(excursion, story.fridge, false).excursion(UUID.randomUUID(), elsewhere, true)
                .requested(request, "quito-hcam").reserved(reservation, request).dispatched(reservation, request)
                .excursion(UUID.randomUUID(), story.fridge, true);

        assertThat(chain().excursions()).extracting(UnitChain.Excursion::excursionId).containsExactly(excursion);
        assertThat(chain().timeline()).extracting(ChainEvent::eventType)
                .filteredOn(type -> type.startsWith("coldchain")).hasSize(2);
    }

    @Test
    void aUnitThatMovedToAnotherFridgeLeavesTheExcursionsOfTheFirst() {
        UUID secondFridge = UUID.randomUUID();
        story.registered().available().blocked("MANUAL", null, null).available(secondFridge)
                .excursion(UUID.randomUUID(), story.fridge, false).excursion(excursion, secondFridge, false);

        assertThat(chain().excursions()).extracting(UnitChain.Excursion::excursionId).containsExactly(excursion);
        assertThat(chain().fridgeId()).isEqualTo(secondFridge);
    }

    @Test
    void anExcursionThatIsStillGoingOnCounts() {
        story.registered().excursion(excursion, story.fridge, false).available();
        List<ChainEvent> open = story.without("coldchain.excursion.closed");

        assertThat(UnitChain.of(story.unit, open).excursions()).singleElement()
                .satisfies(e -> assertThat(e.endedAt()).isNull());
        assertThat(chain().excursions()).as("it ended before the unit arrived").isEmpty();
    }

    // --- what does not belong -------------------------------------------------------------------------------------

    @Test
    void theEventsOfOtherUnitsAreIgnored() {
        UnitChain alone = UnitChain.of(delivered().unit, story.events);
        List<ChainEvent> all = new ArrayList<>(story.events);
        Story stranger = new Story();
        UUID otherReservation = UUID.randomUUID();
        all.addAll(stranger.donated().registered().available().reserved(otherReservation, request)
                .released(otherReservation, request, "EXPIRED", stranger.unit).discarded("DAMAGED", null, null).events);
        all.addAll(new Story().add("distribution.request.reserved", request, 5, "requestId", request, "hospitalCode",
                "quito-hcam", "reservationId", otherReservation, "unitIds", List.of(stranger.unit.toString())).events);

        assertThat(UnitChain.of(story.unit, all)).isEqualTo(alone);
    }

    @Test
    void aPayloadWithAnotherShapeIsNoError() {
        story.registered().add("inventory.unit.available", story.unit, 1, "unitId", story.unit, "fridgeId", "not-an-id",
                "bloodType", 7, "expiresAt", "tomorrow", "bankId", Map.of(), "donationId", List.of());

        assertThat(chain().state()).isEqualTo(State.AVAILABLE);
        assertThat(chain().bloodType()).isNull();
        assertThat(chain().bankId()).isEqualTo(story.bank);
        assertThat(chain().fridgeId()).isNull();
    }

    // --- what an event is about -----------------------------------------------------------------------------------

    @Test
    void anEventSaysWhatItIsAbout() {
        story.donated().registered().excursion(excursion, story.fridge, false).reserved(reservation, request)
                .requested(request, "quito-hcam").delivered(reservation, request);
        story.add("inventory.stock.critical", story.bank, 1, "bankId", story.bank);
        story.add("inventory.unit.repainted", story.unit, 9, "unitId", story.unit);
        story.add("distribution.request.dispatched", request, 3, "requestId", request, "reservationId", reservation,
                "unitIds", List.of(story.unit.toString(), "not-an-id"));
        Ref unit = new Ref(Ref.Kind.UNIT, story.unit);
        Ref other = new Ref(Ref.Kind.UNIT, story.other);

        assertThat(story.events).extracting(ChainEvent::refs).containsExactly(
                Set.of(new Ref(Ref.Kind.DONATION, story.donation)), Set.of(unit),
                Set.of(new Ref(Ref.Kind.EXCURSION, excursion), new Ref(Ref.Kind.FRIDGE, story.fridge)),
                Set.of(new Ref(Ref.Kind.EXCURSION, excursion), new Ref(Ref.Kind.FRIDGE, story.fridge)),
                Set.of(new Ref(Ref.Kind.RESERVATION, reservation), unit, other),
                Set.of(new Ref(Ref.Kind.REQUEST, request)),
                Set.of(new Ref(Ref.Kind.RESERVATION, reservation), unit, other),
                Set.of(), Set.of(), Set.of(new Ref(Ref.Kind.REQUEST, request), unit));
    }
}
