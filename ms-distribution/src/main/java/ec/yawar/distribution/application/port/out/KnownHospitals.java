package ec.yawar.distribution.application.port.out;

import ec.yawar.distribution.domain.HospitalCode;

/** The hospitals that logistics can register a request for. The catalogue of hospitals (RF-24) will answer this. */
public interface KnownHospitals {

    boolean contains(HospitalCode hospital);
}
