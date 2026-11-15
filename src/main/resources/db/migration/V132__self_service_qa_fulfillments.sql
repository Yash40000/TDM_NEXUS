CREATE TABLE self_service_qa_fulfillments (
    id VARCHAR(36) PRIMARY KEY,
    owner_user_id BIGINT NOT NULL REFERENCES forge_users(id),
    entity_id BIGINT NOT NULL REFERENCES business_entities(id),
    environment_id BIGINT NOT NULL,
    generation_id VARCHAR(36) UNIQUE,
    plan_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_self_service_qa_fulfillments_owner
    ON self_service_qa_fulfillments(owner_user_id, created_at);
