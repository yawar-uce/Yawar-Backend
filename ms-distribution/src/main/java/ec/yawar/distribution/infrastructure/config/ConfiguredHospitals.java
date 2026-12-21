package ec.yawar.distribution.infrastructure.config;

import ec.yawar.distribution.application.port.out.KnownHospitals;
import ec.yawar.distribution.domain.HospitalCode;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * {@link KnownHospitals} from {@code yawar.distribution.hospitals}, the sites of the Active Directory that are
 * hospitals. Temporary: the catalogue of hospitals (RF-24) replaces it. A list that is empty or has a malformed code
 * stops the start of the service, instead of refusing every request of logistics later.
 */
@Component
class ConfiguredHospitals implements KnownHospitals {

    private final Set<HospitalCode> hospitals;

    ConfiguredHospitals(@Value("${yawar.distribution.hospitals}") List<String> codes) {
        this.hospitals = codes.stream().map(String::strip).map(HospitalCode::new).collect(Collectors.toSet());
        if (hospitals.isEmpty()) {
            throw new IllegalArgumentException("yawar.distribution.hospitals needs at least one hospital");
        }
    }

    @Override
    public boolean contains(HospitalCode hospital) {
        return hospitals.contains(hospital);
    }
}
