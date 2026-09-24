-- Architecture-optional, owner-scoped synthetic JSON specifications. Immutable after review.
CREATE TABLE scenario_data_spec (
    id VARCHAR(36) PRIMARY KEY,
    owner_user_id BIGINT NOT NULL,
    name VARCHAR(160) NOT NULL,
    plan_json TEXT NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    engine_version VARCHAR(20) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_scenario_data_owner ON scenario_data_spec(owner_user_id, created_at);

CREATE TABLE scenario_data_run (
    id VARCHAR(36) PRIMARY KEY,
    spec_id VARCHAR(36) NOT NULL REFERENCES scenario_data_spec(id),
    owner_user_id BIGINT NOT NULL,
    request_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    seed VARCHAR(128) NOT NULL,
    record_count INTEGER NOT NULL,
    output_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE(owner_user_id, request_key)
);
