package ec.yawar.analytics.application.publication;

/** The broker did not confirm a message. The reason never has anything of the message. */
public class PublicationFailedException extends RuntimeException {

    public PublicationFailedException(String reason) {
        super(reason);
    }
}
