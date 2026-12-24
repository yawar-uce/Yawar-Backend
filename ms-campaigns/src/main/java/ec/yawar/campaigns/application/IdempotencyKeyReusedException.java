package ec.yawar.campaigns.application;

/** The Idempotency-Key was already used to create a campaign with other data. */
public class IdempotencyKeyReusedException extends RuntimeException {
}
