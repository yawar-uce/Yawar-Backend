-- Reservations in a row that ran out without a dispatch. Apart from attempts, which counts what went wrong.
ALTER TABLE distribution_request
    ADD COLUMN expiries_in_a_row INT NOT NULL DEFAULT 0 CHECK (expiries_in_a_row >= 0);
