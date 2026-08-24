-- Durable metadata for generated Entity Architecture file/API receivers. Clear payloads never enter
-- plan_json or result_json; they are encrypted by ManagedFileVault and referenced by opaque keys.
CREATE TABLE be_execution_output_artifacts (
  id                    BIGSERIAL PRIMARY KEY,
  entity_id             BIGINT NOT NULL REFERENCES business_entities(id) ON DELETE CASCADE,
  execution_plan_id     BIGINT NOT NULL REFERENCES be_entity_execution_plans(id) ON DELETE CASCADE,
  engine_run_id         VARCHAR(120),
  application_slice     VARCHAR(240),
  application_label     VARCHAR(500),
  target_type           VARCHAR(24) NOT NULL CHECK (target_type IN ('CSV','XLSX','JSON','SQL_SCRIPT','HTTP_API')),
  file_name             VARCHAR(500) NOT NULL,
  content_type          VARCHAR(160) NOT NULL,
  storage_key           VARCHAR(120) NOT NULL UNIQUE,
  key_salt              VARCHAR(120) NOT NULL,
  payload_iv            VARCHAR(120) NOT NULL,
  size_bytes            BIGINT NOT NULL CHECK (size_bytes >= 0),
  sha256                VARCHAR(64) NOT NULL,
  row_count             BIGINT NOT NULL DEFAULT 0 CHECK (row_count >= 0),
  status                VARCHAR(40) NOT NULL,
  delivery_status       VARCHAR(40),
  http_status           INTEGER,
  delivered_rows        BIGINT CHECK (delivered_rows IS NULL OR delivered_rows >= 0),
  delivery_attempts     INTEGER NOT NULL DEFAULT 0 CHECK (delivery_attempts >= 0),
  endpoint_host         VARCHAR(255),
  error_reference       VARCHAR(40),
  created_by            VARCHAR(255) NOT NULL,
  created_at            TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  expires_at            TIMESTAMP NOT NULL
);

CREATE INDEX idx_be_output_plan_created
  ON be_execution_output_artifacts(execution_plan_id, created_at DESC, id DESC);

CREATE INDEX idx_be_output_run
  ON be_execution_output_artifacts(engine_run_id, id);

CREATE INDEX idx_be_output_expiry
  ON be_execution_output_artifacts(expires_at);
