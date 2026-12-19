package ec.yawar.distribution.application.port.out;

import ec.yawar.distribution.application.HospitalCodeRequiredException;
import ec.yawar.distribution.application.HospitalSiteException;
import ec.yawar.distribution.application.UnknownHospitalException;
import ec.yawar.distribution.domain.HospitalCode;
import java.util.Optional;

/** Which hospital the caller acts for. For a hospital user it comes from the token and from nowhere else. */
public interface CallerHospital {

    /** @throws HospitalSiteException the token names no usable hospital */
    HospitalCode required();

    /**
     * The hospital of a new request: the one that logistics names (RF-25), and for everybody else their own.
     *
     * @param named the hospital in the body, if any
     * @throws HospitalCodeRequiredException logistics did not name one
     * @throws UnknownHospitalException logistics named a hospital that is not registered
     * @throws HospitalSiteException the token names no usable hospital, or the caller named another one
     */
    HospitalCode orderingFor(Optional<HospitalCode> named);

    /**
     * The only hospital whose requests the caller may see; empty for the staff, who see all of them.
     *
     * @throws HospitalSiteException the caller is not staff and the token names no usable hospital
     */
    Optional<HospitalCode> restriction();
}
