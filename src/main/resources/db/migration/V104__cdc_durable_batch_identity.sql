-- Keep existing checkpoints/history intact. Pre-upgrade rows intentionally have no invented
-- event identity; PostgreSQL resumes at complete commit boundaries and skips older envelopes.
ALTER TABLE cdc_capture ADD COLUMN capture_epoch VARCHAR(36) NOT NULL DEFAULT 'legacy';
ALTER TABLE cdc_change ADD COLUMN source_event_key VARCHAR(180);

-- Non-PostgreSQL/legacy events may have NULL keys. Each future qualified source event is
-- identified by capture epoch + log position + transaction id + ordinal, not its row value.
CREATE UNIQUE INDEX uq_cdc_change_source_event ON cdc_change(capture_id, source_event_key);
