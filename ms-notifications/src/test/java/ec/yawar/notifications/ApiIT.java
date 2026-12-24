package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import ec.yawar.notifications.application.recipient.FollowDonors;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/** What the tests of the API share. */
abstract class ApiIT extends AbstractNotificationsIT {

    static final String BASE = "/api/v1/notifications";

    @Autowired FollowDonors donors;

    /** A donor this service already knows. */
    record Donor(UUID id, String user, String email) {

        JwtRequestPostProcessor token() {
            return token(email, true);
        }

        JwtRequestPostProcessor token(String address, boolean verified) {
            return jwt().jwt(j -> j.subject(user).claim("email", address).claim("email_verified", verified))
                    .authorities(new SimpleGrantedAuthority("ROLE_donor"));
        }
    }

    Donor donor() {
        Donor donor = unknownDonor();
        donors.change(donor.id, r -> r.withEligibility(donor.user, true, 0));
        return donor;
    }

    Donor unknownDonor() {
        UUID id = UUID.randomUUID();
        return new Donor(id, "user-of-" + id, "d" + id + "@example.com");
    }

    MockHttpServletResponse call(MockHttpServletRequestBuilder request, JwtRequestPostProcessor user) throws Exception {
        MockHttpServletResponse response = mvc.perform(user == null ? request : request.with(user)).andReturn()
                .getResponse();
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        return response;
    }

    JsonNode json(int status, MockHttpServletRequestBuilder request, JwtRequestPostProcessor user) throws Exception {
        MockHttpServletResponse response = call(request, user);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        return codec.mapper().readTree(response.getContentAsString());
    }

    JsonNode problem(int status, String code, MockHttpServletRequestBuilder request, JwtRequestPostProcessor user)
            throws Exception {
        MockHttpServletResponse response = call(request, user);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        JsonNode problem = codec.mapper().readTree(response.getContentAsString());
        assertThat(problem.path("type").asString()).isEqualTo("https://yawar.ec/problems/" + code);
        assertThat(problem.path("title").asString()).isNotBlank();
        assertThat(problem.path("detail").asString()).isNotBlank();
        assertThat(problem.path("instance").asString()).startsWith(BASE);
        return problem;
    }

    static MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder request, String json) {
        return request.contentType(MediaType.APPLICATION_JSON).content(json);
    }
}
