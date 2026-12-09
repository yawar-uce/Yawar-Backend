package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.UserId;

/** The accounts of the identity provider (Keycloak), as far as deleting one needs them (ADR-047). */
public interface IdentityAccounts {

    /**
     * Whether the account may be deleted, as the provider sees it now, not as a token says: a donor that comes from no
     * directory (federation link) and holds no staff role. An account that no longer exists may be.
     *
     * @throws UnavailableException when the provider cannot say
     */
    boolean mayBeDeleted(UserId account);

    /**
     * Deletes the account; one that no longer exists is deleted already.
     *
     * @throws UnavailableException when the provider did not do it
     */
    void delete(UserId account);

    /** The reason names neither the account nor anything the provider answered with. */
    class UnavailableException extends RuntimeException {
        public UnavailableException(String reason) {
            super(reason);
        }
    }
}
