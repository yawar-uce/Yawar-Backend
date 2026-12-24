package ec.yawar.traceability.infrastructure.messaging;

import ec.yawar.traceability.domain.ledger.JsonText;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/** The one way a payload is written, so that its hash can be computed again. */
final class CanonicalJson {

    /** The Keycloak account of a person: it is never kept (LOPDP). */
    private static final String USER_ID = "userId";

    private CanonicalJson() {
    }

    static String withoutUserId(JsonNode node) {
        if (node.isObject()) {
            Map<String, JsonNode> members = new TreeMap<>();
            node.properties().forEach(member -> {
                if (!USER_ID.equalsIgnoreCase(member.getKey())) {
                    members.put(member.getKey(), member.getValue());
                }
            });
            return members.entrySet().stream()
                    .map(member -> JsonText.quote(member.getKey()) + ":" + withoutUserId(member.getValue()))
                    .collect(Collectors.joining(",", "{", "}"));
        }
        if (node.isArray()) {
            return node.valueStream().map(CanonicalJson::withoutUserId).collect(Collectors.joining(",", "[", "]"));
        }
        if (node.isString()) {
            return JsonText.quote(node.asString());
        }
        if (node.isIntegralNumber()) {
            return node.bigIntegerValue().toString();
        }
        if (node.isNumber()) {
            return node.decimalValue().stripTrailingZeros().toString();
        }
        return node.toString();   // true, false, null
    }
}
