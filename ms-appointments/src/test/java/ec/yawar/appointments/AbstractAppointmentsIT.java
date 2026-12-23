package ec.yawar.appointments;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real PostgreSQL 16 and RabbitMQ 4.2, started once per JVM and shared by the API ITs of the donation points
 * (acceptance, behaviour and contract). The whole stack runs: security filter chain, controller, use cases,
 * repositories. Only the JWT decoder is replaced (tokens are built with {@code jwt()}, as in ms-donors).
 *
 * <p>Time is a test clock set to {@link #NOW} before every test (and moved only by the test that needs it), so no
 * result depends on the wall clock or on midnight in America/Guayaquil. {@link #NOW} lies in 2090 on purpose: the
 * slot repository also compares with the database {@code now()} ("future" slots), and 2090 stays in the future for
 * that comparison whenever the suite runs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Import(AbstractAppointmentsIT.TestClockConfig.class)
public abstract class AbstractAppointmentsIT {

    protected static final String POINTS = "/api/v1/donation-points";
    protected static final ZoneId ECUADOR = ZoneId.of("America/Guayaquil");

    /** Anchor: 10:00 local time (UTC-5, no daylight saving) on 2090-03-04. */
    protected static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    protected static final LocalDate TODAY = LocalDate.of(2090, 3, 4);

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("appointments_db");

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");

    static {
        POSTGRES.start();
        RABBIT.start();
    }

    /** A clock the test moves explicitly; everything in the application reads this one. */
    public static final class TestClock extends Clock {
        private volatile Instant instant = NOW;

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClockConfig {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    protected static final ObjectMapper JSON = JsonMapper.builder().build();

    @MockitoBean JwtDecoder jwtDecoder;
    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcClient jdbc;
    @Autowired TestClock clock;

    @BeforeEach
    void resetStateAndClock() {
        clock.set(NOW);
        jdbc.sql("DELETE FROM appointment").update();
        jdbc.sql("DELETE FROM eligibility").update();
        jdbc.sql("DELETE FROM slot").update();
        jdbc.sql("DELETE FROM donation_point").update(); // schedules cascade
    }

    protected void moveClockTo(Instant instant) {
        clock.set(instant);
    }

    // --- tokens -----------------------------------------------------------------------------------------------

    protected static JwtRequestPostProcessor recruitment() {
        return role("recruitment");
    }

    protected static JwtRequestPostProcessor administrator() {
        return role("administrator");
    }

    protected static JwtRequestPostProcessor donor() {
        return role("donor");
    }

    protected static JwtRequestPostProcessor role(String role) {
        return jwt().jwt(j -> j.subject(UUID.randomUUID().toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    // --- request bodies ---------------------------------------------------------------------------------------

    protected static Map<String, Object> window(DayOfWeek day, String opens, String closes, int slotMinutes,
            int capacity) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dayOfWeek", day.name());
        m.put("opens", opens);
        m.put("closes", closes);
        m.put("slotMinutes", slotMinutes);
        m.put("capacity", capacity);
        return m;
    }

    /** The same opening window every day of the week. */
    protected static List<Map<String, Object>> daily(String opens, String closes, int slotMinutes, int capacity) {
        return Arrays.stream(DayOfWeek.values()).map(d -> window(d, opens, closes, slotMinutes, capacity))
                .toList();
    }

    /** Two slots of 60 minutes a day (14:00 and 15:00 local), 4 places each, every day. */
    protected static List<Map<String, Object>> afternoons() {
        return daily("14:00", "16:00", 60, 4);
    }

    protected static Map<String, Object> fixedBody(String name) {
        return body("FIXED", name, null, null, afternoons());
    }

    protected static Map<String, Object> driveBody(String name, LocalDate from, LocalDate to) {
        return body("TEMPORARY", name, from, to, afternoons());
    }

    protected static Map<String, Object> body(String type, String name, LocalDate from, LocalDate to,
            List<Map<String, Object>> schedules) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (type != null) {
            m.put("type", type);
        }
        m.put("name", name);
        m.put("address", "Av. Colombia y Elia Liut");
        m.put("lat", -0.2102);
        m.put("lon", -78.5043);
        if (from != null) {
            m.put("validFrom", from.toString());
        }
        if (to != null) {
            m.put("validTo", to.toString());
        }
        m.put("schedules", new ArrayList<>(schedules));
        return m;
    }

    /** The body of a PUT: the same data without the type, plus the optional status. */
    protected static Map<String, Object> edit(Map<String, Object> createBody, String status) {
        Map<String, Object> m = new LinkedHashMap<>(createBody);
        m.remove("type");
        if (status != null) {
            m.put("status", status);
        }
        return m;
    }

    protected static String json(Object value) {
        return JSON.writeValueAsString(value);
    }

    // --- calls ------------------------------------------------------------------------------------------------

    /** A point created through the API: its id and the ETag of its first version. */
    protected record Created(UUID id, String etag) {
    }

    protected Created create(Map<String, Object> body) throws Exception {
        var response = mvc.perform(post(POINTS).with(recruitment()).contentType(MediaType.APPLICATION_JSON)
                        .content(json(body)))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String location = response.getHeader("Location");
        return new Created(UUID.fromString(location.substring(location.lastIndexOf('/') + 1)),
                response.getHeader("ETag"));
    }

    protected ResultActions putPoint(UUID id, String ifMatch, Map<String, Object> body, JwtRequestPostProcessor token)
            throws Exception {
        MockHttpServletRequestBuilder request = put(POINTS + "/" + id).with(token)
                .contentType(MediaType.APPLICATION_JSON).content(json(body));
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return mvc.perform(request);
    }

    protected ResultActions putAsStaff(Created point, Map<String, Object> body) throws Exception {
        return putPoint(point.id(), point.etag(), body, recruitment());
    }

    protected ResultActions list(JwtRequestPostProcessor token, String query) throws Exception {
        return mvc.perform(get(POINTS + query).with(token));
    }

    protected ResultActions list(JwtRequestPostProcessor token) throws Exception {
        return list(token, "");
    }

    protected ResultActions one(UUID id, JwtRequestPostProcessor token) throws Exception {
        return mvc.perform(get(POINTS + "/" + id).with(token));
    }

    /** An RFC 7807 answer of this service: status, media type {@code application/problem+json} and problem type. */
    protected static ResultActions expectProblem(ResultActions result, int status, String type) throws Exception {
        return result.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/" + type))
                .andExpect(jsonPath("$.status").value(status));
    }

    protected long slotCount(UUID pointId) {
        return jdbc.sql("SELECT count(*) FROM slot WHERE point_id = ?").param(pointId).query(Long.class).single();
    }

    /** The start of a slot at the given local time of the given local date, as the API renders it. */
    protected static String startsAt(LocalDate date, String localTime) {
        return date.atTime(java.time.LocalTime.parse(localTime)).atZone(ECUADOR).toInstant().toString();
    }
}
