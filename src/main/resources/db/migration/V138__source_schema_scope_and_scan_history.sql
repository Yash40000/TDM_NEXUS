ALTER TABLE data_sources ADD COLUMN schema_scope VARCHAR(128);
CREATE TABLE discovery_run_history (
 job_id VARCHAR(64) PRIMARY KEY,
 owner_username VARCHAR(255) NOT NULL,
 data_source_id BIGINT NOT NULL,
 requested_schema VARCHAR(256),
 resolved_schema VARCHAR(256),
 started_at TIMESTAMP NOT NULL,
 snapshot_json TEXT NOT NULL
);
CREATE INDEX idx_discovery_history_owner ON discovery_run_history(owner_username, started_at);
