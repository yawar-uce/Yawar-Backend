package ec.yawar.campaigns.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * How many donors could be invited, never who. {@code requestId} is the question that is waiting for its number (the
 * {@code audienceId} of the command to ms-donors); an answer to an older question is ignored.
 *
 * @param total     donors who could be invited; null while no number is known
 * @param countedAt when {@code total} was counted
 * @param requestId the question in flight; null once it was answered
 */
public record Audience(Status status, Integer total, Instant countedAt, UUID requestId) {

    public enum Status {
        PENDING, COUNTED
    }

    public static Audience pending(UUID requestId) {
        return new Audience(Status.PENDING, null, null, requestId);
    }

    public static Audience counted(int total, Instant at) {
        return new Audience(Status.COUNTED, total, at, null);
    }
}
