-- One durable allocator for this installation. Fixed child strides preserve uniqueness across configs.
CREATE TABLE banking_data_allocator (
    id INTEGER PRIMARY KEY,
    namespace VARCHAR(36),
    next_customer BIGINT NOT NULL,
    CHECK (next_customer >= 1 AND next_customer <= 1000000001)
);
INSERT INTO banking_data_allocator(id, namespace, next_customer) VALUES(1, NULL, 1);

-- Immutable snapshots: replay/download never regenerate with a newer engine or reserve more IDs.
CREATE TABLE banking_data_run (
    id VARCHAR(36) PRIMARY KEY,
    owner_user_id BIGINT NOT NULL,
    request_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    name VARCHAR(160) NOT NULL,
    config_json TEXT NOT NULL,
    seed VARCHAR(128) NOT NULL,
    namespace VARCHAR(36) NOT NULL,
    first_customer BIGINT NOT NULL,
    last_customer BIGINT NOT NULL,
    output_hash VARCHAR(64) NOT NULL,
    output_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE(owner_user_id,request_key)
);
CREATE INDEX ix_banking_data_owner ON banking_data_run(owner_user_id,created_at);
