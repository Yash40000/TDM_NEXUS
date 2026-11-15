CREATE TABLE unstructured_file_reviews (
    id VARCHAR(36) PRIMARY KEY,
    owner_user_id BIGINT NOT NULL,
    profile_id BIGINT NOT NULL,
    profile_version INTEGER NOT NULL,
    rules_sha256 VARCHAR(64) NOT NULL,
    source_sha256 VARCHAR(64) NOT NULL,
    original_filename VARCHAR(500) NOT NULL,
    detected_format VARCHAR(255) NOT NULL,
    output_strategy VARCHAR(50) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMP NOT NULL,
    consumed_job_id BIGINT
);
CREATE INDEX idx_unstructured_file_reviews_owner ON unstructured_file_reviews(owner_user_id, expires_at);
ALTER TABLE unstructured_masking_jobs ADD COLUMN rules_snapshot_json TEXT;
