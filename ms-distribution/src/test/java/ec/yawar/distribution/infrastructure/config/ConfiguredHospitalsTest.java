package ec.yawar.distribution.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import ec.yawar.distribution.domain.HospitalCode;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConfiguredHospitalsTest {

    @Test
    void knowsOnlyTheHospitalsOfTheList() {
        ConfiguredHospitals hospitals = new ConfiguredHospitals(List.of("quito-hcam", " guayaquil-htmc "));

        assertThat(hospitals.contains(new HospitalCode("quito-hcam"))).isTrue();
        assertThat(hospitals.contains(new HospitalCode("guayaquil-htmc"))).isTrue();
        assertThat(hospitals.contains(new HospitalCode("quito-hee"))).isFalse();
    }

    @Test
    void aWrongListStopsTheService() {
        assertThatIllegalArgumentException().isThrownBy(() -> new ConfiguredHospitals(List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConfiguredHospitals(List.of("Quito HCAM")));
    }
}
