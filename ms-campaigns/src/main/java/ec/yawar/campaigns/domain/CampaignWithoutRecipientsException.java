package ec.yawar.campaigns.domain;

/** The count of the campaign is zero: there is nobody to invite, so it cannot be launched. */
public class CampaignWithoutRecipientsException extends RuntimeException {
}
