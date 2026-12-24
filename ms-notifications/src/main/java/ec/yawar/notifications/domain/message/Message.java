package ec.yawar.notifications.domain.message;

/**
 * A text for people, without markup.
 *
 * @param body it is understood without opening the link
 * @param link path of the web app; null when there is none
 */
public record Message(Kind kind, String title, String body, String link) {
}
