-- Durable Entity Architecture workspaces and immutable lifecycle history.
ALTER TABLE business_entities ADD COLUMN IF NOT EXISTS architecture_json TEXT;
ALTER TABLE business_entities ADD COLUMN IF NOT EXISTS architecture_graph_json TEXT;
ALTER TABLE business_entities ADD COLUMN IF NOT EXISTS architecture_layout_json TEXT;
ALTER TABLE business_entities ADD COLUMN IF NOT EXISTS architecture_expanded_json TEXT;
ALTER TABLE business_entities ADD COLUMN IF NOT EXISTS architecture_plan_mode VARCHAR(24);
ALTER TABLE business_entities ADD COLUMN IF NOT EXISTS root_application_id VARCHAR(200);
ALTER TABLE business_entities ADD COLUMN IF NOT EXISTS current_version_no INTEGER NOT NULL DEFAULT 0;
ALTER TABLE business_entities ADD COLUMN IF NOT EXISTS published_version_no INTEGER;
ALTER TABLE business_entities ADD COLUMN IF NOT EXISTS published_at TIMESTAMP;

ALTER TABLE business_entity_members ADD COLUMN IF NOT EXISTS application_id VARCHAR(200);
ALTER TABLE business_entity_members ADD COLUMN IF NOT EXISTS compiled_filter_expr TEXT;
ALTER TABLE business_entity_members ADD COLUMN IF NOT EXISTS traversal_strategy VARCHAR(24) NOT NULL DEFAULT 'INHERIT';

CREATE TABLE business_entity_architecture_versions (
  id                    BIGSERIAL PRIMARY KEY,
  entity_id             BIGINT NOT NULL REFERENCES business_entities(id) ON DELETE CASCADE,
  version_no            INTEGER NOT NULL,
  lifecycle_status      VARCHAR(24) NOT NULL,
  definition_json       TEXT NOT NULL,
  graph_json            TEXT NOT NULL,
  layout_json           TEXT NOT NULL,
  expanded_state_json   TEXT NOT NULL,
  plan_mode             VARCHAR(24) NOT NULL,
  change_reason         VARCHAR(500),
  created_by            VARCHAR(200),
  created_at            TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uq_be_architecture_version UNIQUE (entity_id, version_no)
);

CREATE INDEX idx_be_architecture_version_entity
  ON business_entity_architecture_versions(entity_id, version_no DESC);

CREATE INDEX idx_be_member_application
  ON business_entity_members(entity_id, application_id, schema_name, table_name);
