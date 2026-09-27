-- Stable physical target fingerprints prevent connection aliases from bypassing uncertain runs.
-- Existing NULL values intentionally block all targets of that entity until reconciliation.
ALTER TABLE be_entity_task_runs ADD COLUMN physical_targets_json TEXT;
