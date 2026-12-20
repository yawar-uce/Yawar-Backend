package ec.yawar.inventory.application.port.out;

/**
 * Who is making the change that is being stored: the signed-in staff member, or the service itself when the change
 * comes from a message or a job. It is an identifier, never a name (no personal data in the history).
 */
public interface CurrentActor {

    /** The actor of everything nobody is signed in for: consumers, the saga commands and the scheduled jobs. */
    String SYSTEM = "system";

    /** The user id of the caller ({@code sub} of the access token), or {@link #SYSTEM}. */
    String id();
}
