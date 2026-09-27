-- A commit that reports an error may still have committed. Such runs are UNCERTAIN and block further
-- runs on the same entity and targets until someone records what the target actually holds.
ALTER TABLE be_entity_task_runs ADD COLUMN target_ids VARCHAR(1000);
ALTER TABLE be_entity_task_runs ADD COLUMN reconciled_outcome VARCHAR(20);
ALTER TABLE be_entity_task_runs ADD COLUMN reconciled_by VARCHAR(200);
ALTER TABLE be_entity_task_runs ADD COLUMN reconciled_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE be_entity_task_runs ADD COLUMN reconcile_note VARCHAR(2000);
