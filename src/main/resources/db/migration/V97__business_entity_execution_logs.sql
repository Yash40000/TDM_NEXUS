-- Append-only operational timeline for one governed Business Entity execution plan.
--
-- This is intentionally separate from the tamper-evident audit ledger: execution logs can be
-- higher-volume, are retained for 45 days, and never contain raw launch/spec/result payloads.
CREATE TABLE be_execution_log_events (
  id                    BIGSERIAL PRIMARY KEY,
  entity_id             BIGINT NOT NULL REFERENCES business_entities(id) ON DELETE CASCADE,
  execution_plan_id     BIGINT NOT NULL REFERENCES be_entity_execution_plans(id) ON DELETE CASCADE,
  execution_run_id      BIGINT REFERENCES be_execution_plan_runs(id) ON DELETE SET NULL,
  engine                VARCHAR(40),
  engine_run_id         VARCHAR(120),
  scope_type            VARCHAR(24) NOT NULL, -- COORDINATOR | APPLICATION | TABLE | CHUNK
  application_slice     VARCHAR(240),
  table_name            VARCHAR(512),
  event_type            VARCHAR(80) NOT NULL,
  level                 VARCHAR(16) NOT NULL,
  status                VARCHAR(40),
  message               VARCHAR(2000) NOT NULL,
  error_code            VARCHAR(120),
  error_reference       VARCHAR(40),
  context_json          TEXT,
  occurred_at           TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_be_exec_log_plan_cursor
  ON be_execution_log_events(execution_plan_id, id);

CREATE INDEX idx_be_exec_log_plan_scope
  ON be_execution_log_events(execution_plan_id, scope_type, application_slice, table_name, id);

CREATE INDEX idx_be_exec_log_engine_run
  ON be_execution_log_events(engine, engine_run_id, id);

CREATE INDEX idx_be_exec_log_retention
  ON be_execution_log_events(occurred_at);
