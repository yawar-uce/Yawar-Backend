package ec.yawar.e2e;

import static io.restassured.RestAssured.given;

import io.restassured.response.Response;

/**
 * The Mailpit HTTP API, to see the alert mails of n8n and those of ms-notifications. Searches by the subject (it carries
 * the label of the fridge, which the test makes unique) or by the address of a donor of the test, so mails of other runs
 * never match.
 */
final class MailpitClient {

    private final String baseUrl;

    MailpitClient(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    private static String query(String subject) {
        return "subject:\"" + subject.replace("\"", "") + "\"";
    }

    /** How many mails have a subject containing {@code subject}. */
    int count(String subject) {
        return found(query(subject));
    }

    /** How many mails were sent to that address. */
    int countTo(String address) {
        return found("to:\"" + address + "\"");
    }

    private int found(String query) {
        Response res = given().baseUri(baseUrl).queryParam("query", query).queryParam("limit", 50)
                .get("/api/v1/search");
        if (res.statusCode() != 200) {
            throw new IllegalStateException("Mailpit search answered " + res.statusCode() + " at " + baseUrl);
        }
        return res.jsonPath().getInt("messages_count");
    }

    /** Deletes the mails of the test (best effort: Mailpit is a dev tool and keeps a bounded number of messages). */
    void delete(String subject) {
        try {
            given().baseUri(baseUrl).queryParam("query", query(subject)).delete("/api/v1/search");
        } catch (RuntimeException e) {
            System.err.println("E2E CLEANUP: the test mails in Mailpit could not be deleted");
        }
    }
}
