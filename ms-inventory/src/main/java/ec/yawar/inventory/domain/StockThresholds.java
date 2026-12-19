package ec.yawar.inventory.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Minimum stock by blood type and site (RF-23, HU-22): the number of AVAILABLE units of a blood type below which a
 * bank is short of it. The most specific rule wins: the one of the bank and type, then the one of the type for every
 * bank, then the default.
 *
 * @param defaultMinimum minimum for a type without a rule of its own
 * @param rules          at most one per (bankId, bloodType); a null bankId means every bank
 * @param version        optimistic-lock version of the whole configuration (the ETag of {@code /thresholds})
 */
public record StockThresholds(int defaultMinimum, List<Rule> rules, long version) {

    public static final int MAX_MINIMUM = 10_000;

    /** @param bankId null = every bank */
    public record Rule(UUID bankId, BloodType bloodType, int minimum) {

        public Rule {
            Objects.requireNonNull(bloodType, "bloodType");
            requireMinimum(minimum);
        }
    }

    public StockThresholds {
        requireMinimum(defaultMinimum);
        rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
        long distinct = rules.stream().map(r -> r.bankId() + "/" + r.bloodType()).distinct().count();
        if (distinct != rules.size()) {
            throw new InvalidThresholdsException("duplicate rule for a bank and blood type");
        }
    }

    public int minimumFor(UUID bankId, BloodType bloodType) {
        Integer forBank = null;
        Integer forType = null;
        for (Rule rule : rules) {
            if (rule.bloodType() != bloodType) {
                continue;
            }
            if (rule.bankId() == null) {
                forType = rule.minimum();
            } else if (rule.bankId().equals(bankId)) {
                forBank = rule.minimum();
            }
        }
        if (forBank != null) {
            return forBank;
        }
        return forType != null ? forType : defaultMinimum;
    }

    /** True when {@code available} units are fewer than the minimum: the stock is critical (HU-22: 9 with 10). */
    public boolean isCritical(UUID bankId, BloodType bloodType, long available) {
        return available < minimumFor(bankId, bloodType);
    }

    private static void requireMinimum(int minimum) {
        if (minimum < 0 || minimum > MAX_MINIMUM) {
            throw new InvalidThresholdsException("a minimum is between 0 and " + MAX_MINIMUM);
        }
    }

    /** The thresholds break a rule; the message is a fixed text (no user input). */
    public static class InvalidThresholdsException extends RuntimeException {

        public static final String ERROR_CODE = "invalid-thresholds";

        public InvalidThresholdsException(String reason) {
            super(reason);
        }
    }
}
