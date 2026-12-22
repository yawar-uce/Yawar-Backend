package ec.yawar.inventory.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A blood unit: the aggregate of ms-inventory. It is born in QUARANTINE from a recorded donation, with the expiry its
 * component fixes, and every later change goes through one of the methods below, which ask {@link UnitStatus} whether
 * the transition exists and then apply the rules of the unit (RN-06). Plain Java: no Spring, no JPA.
 *
 * <p>{@code version} is the optimistic-lock version as stored; the repository returns the unit with the new version
 * after a save, and that number is the {@code aggregateVersion} of the events and the ETag of the API.
 *
 * <p>Every change of state is remembered as a {@link UnitStatusChange} until the unit is stored: the store writes
 * {@link #pendingChanges()} to the history of the unit together with the unit itself, so no path that changes the state
 * can skip the history.
 *
 * <p>{@code donorId} is kept for traceability only: it is never published together with the blood type and never
 * leaves through the REST API (blood type of a person is health data, LOPDP).
 */
public final class BloodUnit {

    /** Longest note of a discard or a quarantine; free text typed by staff that must hold no personal data. */
    public static final int MAX_NOTE = 200;

    private final UUID id;
    private final UUID donationId;
    private final UUID donorId;
    private final Component component;
    private final Instant collectedAt;
    private final Instant expiresAt;
    private final UUID bankId;
    private final long version;
    private BloodType bloodType;
    private UnitStatus status;
    private UUID fridgeId;
    private UUID reservationId;
    private DiscardReason discardReason;
    private String discardNote;
    private final List<UnitStatusChange> pendingChanges = new ArrayList<>();

    private BloodUnit(UUID id, UUID donationId, UUID donorId, BloodType bloodType, Component component,
            Instant collectedAt, Instant expiresAt, UnitStatus status, UUID bankId, UUID fridgeId, UUID reservationId,
            DiscardReason discardReason, String discardNote, long version) {
        this.id = Objects.requireNonNull(id, "id");
        this.donationId = Objects.requireNonNull(donationId, "donationId");
        this.donorId = Objects.requireNonNull(donorId, "donorId");
        this.component = Objects.requireNonNull(component, "component");
        this.collectedAt = Objects.requireNonNull(collectedAt, "collectedAt");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
        this.status = Objects.requireNonNull(status, "status");
        this.bankId = Objects.requireNonNull(bankId, "bankId");
        if (!expiresAt.isAfter(collectedAt)) {
            throw new IllegalArgumentException("expiresAt must be after collectedAt");
        }
        if (version < 0) {
            throw new IllegalArgumentException("version must be >= 0");
        }
        this.bloodType = bloodType;
        this.fridgeId = fridgeId;
        this.reservationId = reservationId;
        this.discardReason = discardReason;
        this.discardNote = discardNote;
        this.version = version;
    }

    /**
     * A new unit of a recorded donation: QUARANTINE, blood type not yet confirmed, expiry from the component.
     *
     * @param bankId the site that holds the unit (the donation point of the donation)
     */
    public static BloodUnit collect(UUID id, UUID donationId, UUID donorId, Component component, Instant collectedAt,
            UUID bankId) {
        Objects.requireNonNull(component, "component");
        BloodUnit unit = new BloodUnit(id, donationId, donorId, null, component, collectedAt,
                component.expiresAt(collectedAt), UnitStatus.QUARANTINE, bankId, null, null, null, null, 0);
        unit.pendingChanges.add(new UnitStatusChange(null, UnitStatus.QUARANTINE, null, null));
        return unit;
    }

    /** A unit as stored; for the persistence adapter only. */
    public static BloodUnit restore(UUID id, UUID donationId, UUID donorId, BloodType bloodType, Component component,
            Instant collectedAt, Instant expiresAt, UnitStatus status, UUID bankId, UUID fridgeId, UUID reservationId,
            DiscardReason discardReason, String discardNote, long version) {
        return new BloodUnit(id, donationId, donorId, bloodType, component, collectedAt, expiresAt, status, bankId,
                fridgeId, reservationId, discardReason, discardNote, version);
    }

    // --- behaviour ----------------------------------------------------------------------------------------------

    /**
     * QUARANTINE → AVAILABLE: staff confirm the blood type and, optionally, the fridge that keeps the unit.
     *
     * @throws InvalidUnitTransitionException the unit is not in QUARANTINE
     * @throws UnitRuleException no blood type, or the unit is already expired
     */
    public void release(BloodType confirmedType, UUID storedInFridge, Instant now) {
        // Not requireTransition: RESERVED → AVAILABLE is allowed too, but only by releaseReservation().
        if (status != UnitStatus.QUARANTINE) {
            throw new InvalidUnitTransitionException(status, UnitStatus.AVAILABLE);
        }
        BloodType type = confirmedType != null ? confirmedType : bloodType;
        if (type == null) {
            throw new UnitRuleException(UnitRuleException.Rule.BLOOD_TYPE_REQUIRED);
        }
        requireNotExpired(now);
        this.bloodType = type;
        if (storedInFridge != null) {
            this.fridgeId = storedInFridge;
        }
        become(UnitStatus.AVAILABLE, null, null, null);
    }

    /** AVAILABLE → RESERVED for one reservation. An expired unit is never reserved (RN-06). */
    public void reserve(UUID reservation, Instant now) {
        Objects.requireNonNull(reservation, "reservation");
        requireTransition(UnitStatus.RESERVED);
        requireNotExpired(now);
        this.reservationId = reservation;
        become(UnitStatus.RESERVED, null, null, null);
    }

    /** RESERVED → AVAILABLE: the reservation was released (compensation or time to live). */
    public void releaseReservation() {
        if (status != UnitStatus.RESERVED) {
            throw new InvalidUnitTransitionException(status, UnitStatus.AVAILABLE);
        }
        this.reservationId = null;
        become(UnitStatus.AVAILABLE, null, null, null);
    }

    /** RESERVED → IN_TRANSIT: the unit left for the hospital. */
    public void dispatch(Instant now) {
        requireTransition(UnitStatus.IN_TRANSIT);
        requireNotExpired(now);
        become(UnitStatus.IN_TRANSIT, null, null, null);
    }

    /** IN_TRANSIT → DELIVERED: the hospital received it. Final. */
    public void deliver() {
        requireTransition(UnitStatus.DELIVERED);
        become(UnitStatus.DELIVERED, null, null, null);
    }

    /**
     * AVAILABLE or RESERVED → QUARANTINE by a decision of staff; the note is optional free text. A reservation the
     * unit belonged to loses it: read {@link #reservationId()} before calling when that matters.
     */
    public void quarantineByStaff(String note) {
        quarantine(QuarantineReason.MANUAL, note, null);
    }

    /** AVAILABLE or RESERVED → QUARANTINE because of a cold-chain excursion of its fridge (HU-15). */
    public void quarantineForExcursion(UUID excursionId) {
        quarantine(QuarantineReason.COLD_CHAIN_EXCURSION, null, Objects.requireNonNull(excursionId, "excursionId"));
    }

    private void quarantine(QuarantineReason reason, String note, UUID excursionId) {
        requireTransition(UnitStatus.QUARANTINE);
        String stored = normalizedNote(note);
        this.reservationId = null;
        become(UnitStatus.QUARANTINE, reason, stored, excursionId);
    }

    /**
     * Any state that is not final → DISCARDED, always with a reason. The note is optional free text.
     *
     * @throws UnitRuleException no reason given
     */
    public void discard(DiscardReason reason, String note) {
        discard(reason, note, null);
    }

    /** A discard caused by a cold-chain excursion: the history of the unit keeps which one. */
    public void discardForExcursion(UUID excursionId) {
        discard(DiscardReason.COLD_CHAIN_BREACH, null, Objects.requireNonNull(excursionId, "excursionId"));
    }

    private void discard(DiscardReason reason, String note, UUID excursionId) {
        if (reason == null) {
            throw new UnitRuleException(UnitRuleException.Rule.DISCARD_REASON_REQUIRED);
        }
        requireTransition(UnitStatus.DISCARDED);
        String stored = normalizedNote(note);
        this.reservationId = null;
        this.discardReason = reason;
        this.discardNote = stored;
        become(UnitStatus.DISCARDED, reason, stored, excursionId);
    }

    /** The note as it is stored: stripped, null when blank. */
    private static String normalizedNote(String note) {
        if (note != null && note.length() > MAX_NOTE) {
            throw new IllegalArgumentException("note is longer than " + MAX_NOTE + " characters");
        }
        return note == null || note.isBlank() ? null : note.strip();
    }

    /** The expiry job: a unit past its expiry is discarded with reason EXPIRED (RF-21). */
    public void expire(Instant now) {
        if (!isExpired(now)) {
            throw new IllegalStateException("the unit has not expired yet");
        }
        discard(DiscardReason.EXPIRED, null);
    }

    public boolean isExpired(Instant now) {
        return !expiresAt.isAfter(Objects.requireNonNull(now, "now"));
    }

    /** The one place where the status changes: the change is remembered for the history of the unit. */
    private void become(UnitStatus target, StatusChangeReason reason, String note, UUID excursionId) {
        pendingChanges.add(new UnitStatusChange(status, target, reason, note, excursionId));
        this.status = target;
    }

    private void requireTransition(UnitStatus target) {
        if (!status.canBecome(target)) {
            throw new InvalidUnitTransitionException(status, target);
        }
    }

    private void requireNotExpired(Instant now) {
        if (isExpired(now)) {
            throw new UnitRuleException(UnitRuleException.Rule.UNIT_EXPIRED);
        }
    }

    // --- state --------------------------------------------------------------------------------------------------

    public UUID id() {
        return id;
    }

    public UUID donationId() {
        return donationId;
    }

    public UUID donorId() {
        return donorId;
    }

    /** Null until staff confirm it at release. */
    public BloodType bloodType() {
        return bloodType;
    }

    public Component component() {
        return component;
    }

    public Instant collectedAt() {
        return collectedAt;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public UnitStatus status() {
        return status;
    }

    public UUID bankId() {
        return bankId;
    }

    /** The fridge that keeps the unit (an id of ms-cold-chain); null when not recorded. */
    public UUID fridgeId() {
        return fridgeId;
    }

    /** The reservation that holds the unit while RESERVED, IN_TRANSIT or DELIVERED; null otherwise. */
    public UUID reservationId() {
        return reservationId;
    }

    public DiscardReason discardReason() {
        return discardReason;
    }

    public String discardNote() {
        return discardNote;
    }

    public long version() {
        return version;
    }

    /** The changes of state made since the unit was created or loaded, oldest first; not stored yet. */
    public List<UnitStatusChange> pendingChanges() {
        return List.copyOf(pendingChanges);
    }

    /**
     * The same unit with the version the store gave it after a save. Its pending changes are gone: the store wrote
     * them with the unit.
     */
    public BloodUnit withVersion(long storedVersion) {
        return new BloodUnit(id, donationId, donorId, bloodType, component, collectedAt, expiresAt, status, bankId,
                fridgeId, reservationId, discardReason, discardNote, storedVersion);
    }
}
