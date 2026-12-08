-- Contact data and preferred channel of the donor (RF-09, YAW-40). Personal data: role-based access, deleted by
-- anonymization (YAW-41).
ALTER TABLE donor
    ADD COLUMN phone             TEXT,
    ADD COLUMN telegram_username TEXT,
    ADD COLUMN preferred_channel TEXT CONSTRAINT ck_donor_channel CHECK (preferred_channel IN ('TELEGRAM', 'EMAIL', 'PUSH'));
