package ec.yawar.appointments.infrastructure.persistence;

import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.Location;
import ec.yawar.appointments.domain.PointSchedule;
import ec.yawar.appointments.domain.PointType;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** Real PostgreSQL 16 (and RabbitMQ 4.2, needed by the platform wiring), started once per JVM. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("it")
abstract class AbstractPersistenceIT {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("appointments_db");

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");

    static {
        POSTGRES.start();
        RABBIT.start();
    }

    static final Location QUITO = new Location(-0.2, -78.5);

    @MockitoBean JwtDecoder jwtDecoder;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void cleanTables() {
        jdbc.sql("DELETE FROM appointment").update();
        jdbc.sql("DELETE FROM eligibility").update();
        jdbc.sql("DELETE FROM slot").update();
        jdbc.sql("DELETE FROM donation_point").update(); // schedules cascade
    }

    /** A schedule open every day of the week, 4 slots of 60 minutes, capacity 3. */
    static List<PointSchedule> everyDay() {
        return Arrays.stream(DayOfWeek.values())
                .map(d -> new PointSchedule(d, LocalTime.of(8, 0), LocalTime.of(12, 0), 60, 3)).toList();
    }

    static DonationPoint fixedPoint(String name) {
        return DonationPoint.create(PointType.FIXED, name, "Av. Colombia", QUITO, null, null, everyDay());
    }

    static DonationPoint drive(LocalDate from, LocalDate to) {
        return DonationPoint.create(PointType.TEMPORARY, "Drive", "Campus", QUITO, from, to, everyDay());
    }
}
