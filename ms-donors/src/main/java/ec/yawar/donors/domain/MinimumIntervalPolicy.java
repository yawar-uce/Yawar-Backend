package ec.yawar.donors.domain;

import java.time.LocalDate;
import java.time.Period;
import java.util.Objects;

/**
 * RN-01: the minimum interval between two donations, configured by sex and counted in calendar months from the date of
 * the last donation (a month-end date clamps: 30 November plus three months is 28 February). A donor whose sex is not
 * known gets the longer of the two, so the rule is never shorter than the donor's own. No clinical criteria (RF-11).
 *
 * <p>Only whole months are accepted, because RN-01 speaks of months and a period with days would count them differently
 * after a month end. A period in years ({@code P1Y}) is normalised to months. Anything else fails at construction, that
 * is, at startup, with a message that names the property.
 */
public final class MinimumIntervalPolicy {

    public static final Period DEFAULT_MALE = Period.ofMonths(3);
    public static final Period DEFAULT_FEMALE = Period.ofMonths(4);

    private final Period male;
    private final Period female;

    public MinimumIntervalPolicy(Period male, Period female) {
        this.male = wholeMonths(male, "male");
        this.female = wholeMonths(female, "female");
    }

    public static MinimumIntervalPolicy defaults() {
        return new MinimumIntervalPolicy(DEFAULT_MALE, DEFAULT_FEMALE);
    }

    /** The first date a donor may donate again after {@code lastDonation}. */
    public LocalDate earliestNextDonation(LocalDate lastDonation, Sex sex) {
        Objects.requireNonNull(lastDonation, "lastDonation");
        if (sex == Sex.MALE) {
            return lastDonation.plus(male);
        }
        if (sex == Sex.FEMALE) {
            return lastDonation.plus(female);
        }
        LocalDate byMale = lastDonation.plus(male);
        LocalDate byFemale = lastDonation.plus(female);
        return byMale.isAfter(byFemale) ? byMale : byFemale;
    }

    /**
     * @param lastDonation the date of the latest donation, null when there is none
     * @param sex          null when unknown
     * @param today        the current local date (America/Guayaquil)
     */
    public DonorEligibility evaluate(LocalDate lastDonation, Sex sex, LocalDate today) {
        Objects.requireNonNull(today, "today");
        return DonorEligibility.of(lastDonation == null ? null : earliestNextDonation(lastDonation, sex), today);
    }

    private static Period wholeMonths(Period period, String name) {
        Objects.requireNonNull(period, name);
        String property = "yawar.donors.eligibility.min-interval." + name;
        if (period.getDays() != 0) {
            throw new IllegalArgumentException(property + " must be a whole number of months (for example P3M or P1Y), "
                    + "but it has days: " + period);
        }
        long months = period.toTotalMonths();
        if (months <= 0) {
            throw new IllegalArgumentException(property + " must be positive, but it is " + period);
        }
        if (months > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(property + " is too long: " + period);
        }
        return Period.ofMonths((int) months);
    }
}
