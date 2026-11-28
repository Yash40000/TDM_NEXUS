CREATE TABLE cdc_masked_sync (
 id VARCHAR(36) PRIMARY KEY, name VARCHAR(160) NOT NULL, source_id BIGINT NOT NULL,
 target_id BIGINT NOT NULL, policy_id BIGINT NOT NULL, owner_id BIGINT NOT NULL,
 config_json TEXT NOT NULL, status VARCHAR(24) NOT NULL DEFAULT 'PAUSED',
 checkpoint BIGINT NOT NULL DEFAULT 0, rows_loaded BIGINT NOT NULL DEFAULT 0,
 last_error VARCHAR(2000), last_run_at TIMESTAMP, next_run_at TIMESTAMP,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_cdc_masked_sync_due ON cdc_masked_sync(status,next_run_at);
CREATE TABLE cdc_masked_sync_run (
 id BIGSERIAL PRIMARY KEY, sync_id VARCHAR(36) NOT NULL REFERENCES cdc_masked_sync(id),
 status VARCHAR(24) NOT NULL, checkpoint BIGINT NOT NULL DEFAULT 0,
 upserts BIGINT NOT NULL DEFAULT 0, deletes BIGINT NOT NULL DEFAULT 0,
 detail VARCHAR(2000), created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_cdc_masked_sync_run_history ON cdc_masked_sync_run(sync_id,created_at);
