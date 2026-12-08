-- Sex is needed for the minimum interval between donations, configured by sex (RN-01, YAW-39).
ALTER TABLE donor ADD COLUMN sex TEXT CONSTRAINT ck_donor_sex CHECK (sex IN ('FEMALE', 'MALE'));
