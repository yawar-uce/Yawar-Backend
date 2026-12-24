package ec.yawar.notifications.domain.message;

import java.util.UUID;

/** Who a message is for: a donor, the staff of a hospital, or everyone with a role. */
public record Audience(String key) {

    public static Audience donor(UUID donorId) {
        return new Audience("donor:" + donorId);
    }

    /** @param site the claim {@code site} of its users, which is the {@code hospitalCode} of the events */
    public static Audience hospital(String site) {
        return new Audience("hospital:" + site);
    }

    public static Audience role(String role) {
        return new Audience("role:" + role);
    }
}
