package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** A pod that starts while RabbitMQ is down (a restart, one more replica) also gets into the balancer and answers. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.rabbitmq.host=localhost", "spring.rabbitmq.port=1"})   // nothing listens there
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Testcontainers
@DirtiesContext
class BrokerDownAtStartIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("appointments_db");

    @MockitoBean JwtDecoder jwtDecoder;
    @Autowired MockMvc mvc;

    @Test
    void itStartsIsReadyAndAnswers() throws Exception {
        assertThat(mvc.perform(get("/health/ready")).andReturn().getResponse().getStatus())
                .as("status of /health/ready").isEqualTo(200);
        mvc.perform(get("/api/v1/donation-points").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_donor"))))
                .andExpect(status().isOk());
    }
}
