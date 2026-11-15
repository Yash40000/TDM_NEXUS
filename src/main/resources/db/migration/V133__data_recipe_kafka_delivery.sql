CREATE TABLE data_recipe_kafka_deliveries (
    id VARCHAR(36) PRIMARY KEY,
    owner_user_id BIGINT NOT NULL REFERENCES forge_users(id),
    spec_id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    request_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    topic VARCHAR(249) NOT NULL,
    status VARCHAR(24) NOT NULL,
    record_count INTEGER NOT NULL,
    acknowledged_count INTEGER NOT NULL DEFAULT 0,
    receipt_json TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_data_recipe_kafka_request UNIQUE (owner_user_id, request_key),
    CONSTRAINT uq_data_recipe_kafka_run_topic UNIQUE (owner_user_id, run_id, topic)
);
CREATE INDEX idx_data_recipe_kafka_run ON data_recipe_kafka_deliveries(owner_user_id, run_id, created_at);
