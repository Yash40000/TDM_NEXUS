-- API flow definitions are versioned; each approval freezes a separate encrypted run contract.
CREATE TABLE api_flow_definition (
    id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(180) NOT NULL,
    description VARCHAR(2000),
    kind VARCHAR(20) NOT NULL,
    entity_id BIGINT,
    owner_user_id BIGINT NOT NULL,
    owner_group_id BIGINT,
    version_no INTEGER NOT NULL,
    published_version INTEGER,
    status VARCHAR(30) NOT NULL,
    definition_json TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL
);
CREATE TABLE api_flow_version (
    flow_id VARCHAR(36) NOT NULL REFERENCES api_flow_definition(id),
    version_no INTEGER NOT NULL,
    definition_json TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL,
    PRIMARY KEY(flow_id, version_no)
);
CREATE TABLE api_flow_run (
    id VARCHAR(36) PRIMARY KEY,
    flow_id VARCHAR(36) NOT NULL REFERENCES api_flow_definition(id),
    flow_name VARCHAR(180) NOT NULL,
    flow_version INTEGER NOT NULL,
    kind VARCHAR(20) NOT NULL,
    owner_user_id BIGINT NOT NULL,
    owner_group_id BIGINT,
    client_request_id VARCHAR(80) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    status VARCHAR(40) NOT NULL,
    record_count INTEGER NOT NULL,
    completed_records INTEGER NOT NULL DEFAULT 0,
    approved_by BIGINT,
    approved_name VARCHAR(180),
    message VARCHAR(1000),
    key_salt VARCHAR(64) NOT NULL,
    state_iv VARCHAR(40) NOT NULL,
    state_cipher TEXT NOT NULL,
    worker_id VARCHAR(36),
    lease_until TIMESTAMP,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    finished_at TIMESTAMP,
    expires_at TIMESTAMP NOT NULL,
    UNIQUE(owner_user_id, client_request_id)
);
CREATE INDEX idx_api_flow_owner ON api_flow_definition(owner_user_id, updated_at);
CREATE INDEX idx_api_flow_run_flow ON api_flow_run(flow_id, created_at);
CREATE INDEX idx_api_flow_run_lease ON api_flow_run(status, lease_until);
