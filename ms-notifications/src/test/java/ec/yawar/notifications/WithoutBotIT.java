package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/** An environment without a bot: the service starts and only offers email. */
@DirtiesContext
@TestPropertySource(properties = "yawar.notifications.telegram.bot-token=")
class WithoutBotIT extends ApiIT {

    @Test
    void onlyEmailIsOffered() throws Exception {
        Donor donor = donor();

        assertThat(json(200, get(BASE + "/settings"), donor.token()).at("/telegram/available").asBoolean()).isFalse();
        assertThat(problem(409, "telegram-not-available", post(BASE + "/telegram-links"), donor.token())
                .path("detail").asString()).isEqualTo("Por ahora solo podemos escribirte por correo.");
    }
}
