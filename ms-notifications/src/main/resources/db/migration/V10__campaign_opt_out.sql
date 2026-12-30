-- Donors who asked for no more invitations of campaigns (YAW-410). A row is a "no"; it goes away when the donor turns the
-- invitations on again, and with the account. It says nothing about the consent or about the messages of appointments.
CREATE TABLE campaign_opt_out (
    donor_id UUID PRIMARY KEY,
    since    TIMESTAMPTZ NOT NULL
);
