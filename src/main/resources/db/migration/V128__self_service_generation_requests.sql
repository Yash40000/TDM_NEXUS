CREATE TABLE self_service_generation_requests (
 id VARCHAR(36) PRIMARY KEY,
 owner_user_id BIGINT NOT NULL REFERENCES forge_users(id),
 entity_id BIGINT NOT NULL REFERENCES business_entities(id),
 architecture_version INTEGER NOT NULL,
 status VARCHAR(30) NOT NULL,
 scenario VARCHAR(3000) NOT NULL,
 root_count INTEGER NOT NULL,
 design_json TEXT NOT NULL,
 plan_id BIGINT REFERENCES be_entity_execution_plans(id),
 run_id VARCHAR(100),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_self_service_generation_owner ON self_service_generation_requests(owner_user_id, created_at);
