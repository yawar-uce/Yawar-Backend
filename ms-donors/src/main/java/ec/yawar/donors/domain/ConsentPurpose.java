package ec.yawar.donors.domain;

/** Purposes a donor consents to (LOPDP). Only DATA_PROCESSING is captured at sign-up. */
public enum ConsentPurpose {
    DATA_PROCESSING,
    COMMUNICATIONS;

    /** The profile cannot exist without processing the data: withdrawing that one means deleting the account. */
    public boolean revocable() {
        return this != DATA_PROCESSING;
    }
}
