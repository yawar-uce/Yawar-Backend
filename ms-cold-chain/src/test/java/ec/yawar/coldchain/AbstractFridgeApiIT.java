package ec.yawar.coldchain;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Helpers of the fridge API tests: the pipeline context plus MockMvc, a role and the registration call. */
abstract class AbstractFridgeApiIT extends AbstractPipelineIT {

    @Autowired MockMvc mvc;

    static RequestPostProcessor role(String role) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    static String body(String label, UUID location, String component, String range) {
        return "{\"label\":\"" + label + "\",\"locationId\":\"" + location + "\",\"component\":\"" + component + "\""
                + (range == null ? "" : "," + range) + "}";
    }

    protected ResultActions register(String key, String body, String role) throws Exception {
        var request = post("/api/v1/fridges").with(role(role)).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mvc.perform(request);
    }

    protected static String key() {
        return "key-" + UUID.randomUUID();
    }

    protected long fridgeRows() {
        return jdbc.sql("SELECT count(*) FROM fridge").query(Long.class).single();
    }
}
