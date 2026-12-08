package ec.yawar.donors;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** HU-04: the donor edits their own data (RF-10). */
class Hu04EditMyDataIT extends AbstractDonorsIT {

    private final UUID sub = UUID.randomUUID();

    @Test
    void hu04_sc1_changesToContactDataChannelAndPointAreSaved() throws Exception {
        UUID point = UUID.randomUUID();
        register();

        save("\"0\"", """
                {"phone":"+593990000000","telegramUsername":"@yawar_donor","preferredChannel":"TELEGRAM",
                 "preferredPointId":"%s"}""".formatted(point))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub)))
                .andExpect(jsonPath("$.phone").value("+593990000000"))
                .andExpect(jsonPath("$.telegramUsername").value("yawar_donor"))
                .andExpect(jsonPath("$.preferredChannel").value("TELEGRAM"))
                .andExpect(jsonPath("$.preferredPointId").value(point.toString()));

        save("\"1\"", """
                {"preferredChannel":"EMAIL"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.preferredChannel").value("EMAIL"))
                .andExpect(jsonPath("$.phone").isEmpty());
    }

    @Test
    void aStaleVersionChangesNothing() throws Exception {
        register();
        save("\"0\"", "{\"phone\":\"0990000000\"}").andExpect(status().isOk());

        save("\"0\"", "{\"phone\":\"0980000000\"}").andExpect(status().isPreconditionFailed());

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub)))
                .andExpect(jsonPath("$.phone").value("0990000000"));
    }

    @Test
    void invalidContactDataIsRejectedNamingTheFieldsOnly() throws Exception {
        register();

        save("\"0\"", "{\"phone\":\"call me\",\"telegramUsername\":\"x\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("phone"))
                .andExpect(jsonPath("$.fields[1]").value("telegramUsername"));
        save("\"0\"", "{\"preferredChannel\":\"FAX\"}").andExpect(status().isBadRequest());
    }

    private void register() throws Exception {
        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(status().isOk());
    }

    private ResultActions save(String ifMatch, String body) throws Exception {
        return mvc.perform(put("/api/v1/donors/me").with(donorToken(sub)).header(HttpHeaders.IF_MATCH, ifMatch)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
