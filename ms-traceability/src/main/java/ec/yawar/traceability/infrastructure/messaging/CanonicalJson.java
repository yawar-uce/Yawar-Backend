package ec.yawar.traceability.infrastructure.messaging;

import tools.jackson.databind.JsonNode;

/** The one way a payload is written, so that its hash can be computed again. */
final class CanonicalJson {

    private CanonicalJson() {
    }

    static String withoutUserId(JsonNode payload) {
        return payload.toString();   // red: not implemented yet
    }
}
