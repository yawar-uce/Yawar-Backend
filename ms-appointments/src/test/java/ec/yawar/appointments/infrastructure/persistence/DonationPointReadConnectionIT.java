package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.domain.DonationPoint;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * With a pool of ONE connection, a read that needs a second connection while the first is busy (a query inside a
 * row mapper) blocks until the 2 s connection timeout and fails. Reads must use a single connection.
 */
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=1")
class DonationPointReadConnectionIT extends AbstractPersistenceIT {

    @Autowired DonationPointRepository points;

    @Test
    void listingSeveralPointsWithSchedulesUsesOneConnection() {
        for (int i = 0; i < 5; i++) {
            points.save(fixedPoint("Point " + i));
        }

        List<DonationPoint> listed = points.findOpenForBooking(Instant.parse("2027-06-14T15:00:00Z"));

        assertThat(listed).hasSize(5);
        assertThat(listed).allSatisfy(p -> assertThat(p.getSchedules()).hasSize(7));
        assertThat(points.findById(listed.get(0).getId())).isPresent();
    }
}
