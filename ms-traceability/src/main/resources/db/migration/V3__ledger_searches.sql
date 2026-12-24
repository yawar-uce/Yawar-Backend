-- The searches of the auditor (YAW-382): by type, by aggregate and by date.
CREATE INDEX ix_event_ledger_type ON event_ledger (event_type, position DESC);
CREATE INDEX ix_event_ledger_aggregate ON event_ledger (aggregate_id, position DESC);
CREATE INDEX ix_event_ledger_occurred ON event_ledger (occurred_at, position);
