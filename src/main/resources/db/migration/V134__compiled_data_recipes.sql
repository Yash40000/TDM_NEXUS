CREATE TABLE data_recipe_compilations (
    id VARCHAR(36) PRIMARY KEY,
    owner_user_id BIGINT NOT NULL REFERENCES forge_users(id),
    origin VARCHAR(32) NOT NULL,
    destination VARCHAR(32) NOT NULL,
    request_json TEXT NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    preview_json TEXT NOT NULL,
    status VARCHAR(24) NOT NULL,
    consumed_run_id VARCHAR(36),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_data_recipe_compilation_owner ON data_recipe_compilations(owner_user_id,created_at);

CREATE TABLE data_recipe_runs (
    id VARCHAR(36) PRIMARY KEY,
    compilation_id VARCHAR(36) NOT NULL REFERENCES data_recipe_compilations(id),
    owner_user_id BIGINT NOT NULL REFERENCES forge_users(id),
    request_key VARCHAR(100) NOT NULL,
    origin VARCHAR(32) NOT NULL,
    destination VARCHAR(32) NOT NULL,
    status VARCHAR(24) NOT NULL,
    requested_count INTEGER NOT NULL,
    completed_count INTEGER NOT NULL DEFAULT 0,
    result_json TEXT,
    message VARCHAR(500),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_data_recipe_run_request UNIQUE (owner_user_id,request_key),
    CONSTRAINT uq_data_recipe_run_compilation UNIQUE (compilation_id)
);
CREATE INDEX idx_data_recipe_runs_owner ON data_recipe_runs(owner_user_id,created_at);
