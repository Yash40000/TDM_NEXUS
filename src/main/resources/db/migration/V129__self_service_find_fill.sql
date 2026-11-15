CREATE TABLE self_service_find_fill_previews (
 id VARCHAR(36) PRIMARY KEY,
 owner_user_id BIGINT NOT NULL REFERENCES forge_users(id),
 entity_id BIGINT NOT NULL REFERENCES business_entities(id),
 architecture_version INTEGER NOT NULL,
 environment_id BIGINT NOT NULL,
 request_json TEXT NOT NULL,
 footprint_json TEXT NOT NULL,
 found_count INTEGER NOT NULL,
 matching_count INTEGER NOT NULL,
 already_reserved_count INTEGER NOT NULL,
 requested_count INTEGER NOT NULL,
 status VARCHAR(24) NOT NULL,
 reservation_id BIGINT,
 generation_id VARCHAR(36),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_self_service_find_fill_owner ON self_service_find_fill_previews(owner_user_id, created_at);

CREATE TABLE self_service_find_fill_topups (
 id VARCHAR(36) PRIMARY KEY,
 preview_id VARCHAR(36) NOT NULL UNIQUE REFERENCES self_service_find_fill_previews(id),
 owner_user_id BIGINT NOT NULL REFERENCES forge_users(id),
 status VARCHAR(24) NOT NULL,
 plan_json TEXT NOT NULL,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
