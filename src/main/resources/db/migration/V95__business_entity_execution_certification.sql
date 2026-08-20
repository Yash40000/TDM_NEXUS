ALTER TABLE be_entity_execution_plans
    ADD COLUMN IF NOT EXISTS reconciliation_json TEXT;

ALTER TABLE be_entity_execution_plans
    ADD COLUMN IF NOT EXISTS certification_json TEXT;

ALTER TABLE be_entity_execution_plans
    ADD COLUMN IF NOT EXISTS reconciled_at TIMESTAMP;

ALTER TABLE be_entity_execution_plans
    ADD COLUMN IF NOT EXISTS certified_at TIMESTAMP;
