package ec.yawar.campaigns.domain;

/** Who asked for the campaign: staff, a stock alert of ms-inventory or a forecast of ms-analytics. */
public enum CampaignOrigin {
    MANUAL, STOCK_ALERT, SHORTAGE_FORECAST
}
