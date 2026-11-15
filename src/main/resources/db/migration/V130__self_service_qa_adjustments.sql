ALTER TABLE self_service_find_fill_previews
    ADD COLUMN near_matches_json TEXT NOT NULL DEFAULT '[]';

CREATE TABLE self_service_find_fill_adjustments (
    id VARCHAR(36) PRIMARY KEY,
    preview_id VARCHAR(36) NOT NULL UNIQUE REFERENCES self_service_find_fill_previews(id),
    owner_user_id BIGINT NOT NULL REFERENCES forge_users(id),
    candidate_id VARCHAR(36) NOT NULL,
    flow_id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL UNIQUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
