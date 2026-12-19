package ec.yawar.distribution.application.port.out;

import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.StatusChange;

/** Tells the other services what happened to a request, in the transaction of the change. */
public interface RequestEvents {

    /** @param request already stored, with the version of the change */
    void statusChanged(DistributionRequest request, StatusChange change);
}
