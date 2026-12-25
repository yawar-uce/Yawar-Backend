package ec.yawar.notifications.application.delivery;

/**
 * How the person who gets an invitation of a campaign stops them, without signing in.
 *
 * @param code one-time; whoever holds it stops the invitations of its donor
 * @param link page of the web app that asks before it stops anything: opening it changes nothing
 */
public record Stop(String code, String link) {

    /** Without the code: a record would write it in a log. */
    @Override
    public String toString() {
        return "Stop[one-time code]";
    }
}
