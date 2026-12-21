package ec.yawar.distribution.application.port.out;

import ec.yawar.distribution.application.HospitalSiteException;
import ec.yawar.distribution.domain.HospitalCode;
import java.util.Optional;

/** Which hospital the caller belongs to. It comes from the token and from nowhere else. */
public interface CallerHospital {

    /** @throws HospitalSiteException the token names no usable hospital */
    HospitalCode required();

    /**
     * The only hospital whose requests the caller may see; empty for the staff, who see all of them.
     *
     * @throws HospitalSiteException the caller is not staff and the token names no usable hospital
     */
    Optional<HospitalCode> restriction();
}
