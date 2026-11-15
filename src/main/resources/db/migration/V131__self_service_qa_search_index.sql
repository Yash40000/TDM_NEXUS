CREATE TABLE self_service_qa_search_snapshots (
    id VARCHAR(36) PRIMARY KEY,
    entity_id BIGINT NOT NULL REFERENCES business_entities(id),
    environment_id BIGINT NOT NULL,
    architecture_version INTEGER NOT NULL,
    environment_revision INTEGER NOT NULL,
    root_count INTEGER NOT NULL,
    row_count INTEGER NOT NULL,
    refreshed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(entity_id, environment_id)
);

CREATE TABLE self_service_qa_search_roots (
    snapshot_id VARCHAR(36) NOT NULL REFERENCES self_service_qa_search_snapshots(id) ON DELETE CASCADE,
    root_id VARCHAR(36) NOT NULL,
    root_key_json TEXT NOT NULL,
    footprint_json TEXT NOT NULL,
    reviewed_values_json TEXT NOT NULL,
    PRIMARY KEY(snapshot_id, root_id)
);

CREATE INDEX idx_self_service_qa_search_environment
    ON self_service_qa_search_snapshots(environment_id, refreshed_at);

ALTER TABLE self_service_find_fill_previews
    ADD COLUMN index_snapshot_id VARCHAR(36);
