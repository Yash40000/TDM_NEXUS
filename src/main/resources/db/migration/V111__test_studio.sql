CREATE TABLE test_studio_suite (
    id VARCHAR(36) PRIMARY KEY,
    root_id VARCHAR(36) NOT NULL,
    version INTEGER NOT NULL,
    owner_user_id BIGINT NOT NULL,
    name VARCHAR(160) NOT NULL,
    definition_json TEXT NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE(root_id, version)
);
CREATE INDEX ix_test_studio_owner ON test_studio_suite(owner_user_id, created_at);
CREATE TABLE test_studio_data_evidence (
    suite_id VARCHAR(36) NOT NULL REFERENCES test_studio_suite(id),
    case_id VARCHAR(80) NOT NULL,
    data_run_id VARCHAR(36) NOT NULL REFERENCES scenario_data_run(id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY(suite_id, case_id, data_run_id)
);
