package ec.yawar.distribution.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.Optional;

/**
 * Whose units are asked for next: the highest priority and, inside it, the oldest request. Every {@code agingStep} a
 * request waits raises it one level, up to EMERGENCY, so a ROUTINE one is never left behind for ever. The age counts
 * from the creation of the request, also when it lost its units and waits again.
 *
 * <p>Inside one priority the oldest is always at least as high as the others, so it is enough to compare the oldest
 * request of each priority.
 */
public record DispatchPolicy(Duration agingStep) {

    public DispatchPolicy {
        if (agingStep == null || !agingStep.isPositive()) {
            throw new IllegalArgumentException("the aging step must be positive");
        }
    }

    public Priority effective(DistributionRequest request, Instant now) {
        long waited = Math.max(0, Duration.between(request.createdAt(), now).toMillis());
        long level = request.order().priority().ordinal() + waited / agingStep.toMillis();
        return Priority.values()[(int) Math.min(level, Priority.EMERGENCY.ordinal())];
    }

    public Optional<DistributionRequest> next(Collection<DistributionRequest> waiting, Instant now) {
        return waiting.stream().min(Comparator
                .comparing((DistributionRequest request) -> effective(request, now), Comparator.reverseOrder())
                .thenComparing(DistributionRequest::createdAt)
                .thenComparing(DistributionRequest::id));
    }
}
