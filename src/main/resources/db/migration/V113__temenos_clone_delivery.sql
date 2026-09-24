CREATE TABLE temenos_clone_delivery (
    id VARCHAR(36) PRIMARY KEY,
    owner_user_id BIGINT NOT NULL,
    execution_id VARCHAR(36) NOT NULL,
    target_source_id BIGINT NOT NULL,
    target_config_hash VARCHAR(64) NOT NULL,
    source_config_hash VARCHAR(64) NOT NULL,
    mappings_json TEXT NOT NULL,
    metadata_fingerprint VARCHAR(64) NOT NULL,
    checks_json TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    message VARCHAR(600) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_temenos_clone_owner ON temenos_clone_delivery(owner_user_id,created_at);
ALTER TABLE temenos_execution ADD COLUMN delivery_plan_id VARCHAR(36);
-- Separate lock row: held across a target transaction without blocking ledger updates.
CREATE TABLE temenos_clone_mutex (execution_id VARCHAR(36) PRIMARY KEY);
