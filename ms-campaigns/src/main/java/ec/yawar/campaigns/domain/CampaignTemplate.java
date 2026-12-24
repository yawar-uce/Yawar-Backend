package ec.yawar.campaigns.domain;

/**
 * A fixed text of an invitation. {@code subject} and {@code body} are exactly what the donor receives: no blood type,
 * no clinical data, no mention of patients, no pressure.
 *
 * @param version grows when the text changes; a launched campaign keeps the version it was launched with
 * @param name    name for the staff who choose it
 */
public record CampaignTemplate(String id, int version, String name, String subject, String body) {
}
