-- Entity tasks run only from a preview of the same settings. The preview stores a hash of its plan
-- (task, capsule version, targets, keys and the entity's table graph); a run names the preview and must
-- produce the same hash. Each preview can be used once.
ALTER TABLE be_entity_task_runs ADD COLUMN plan_hash VARCHAR(64);
ALTER TABLE be_entity_task_runs ADD COLUMN preview_run_id BIGINT;
-- Targets whose transaction was committed, recorded after each commit, so a run that stops half way
-- shows which targets hold its changes.
ALTER TABLE be_entity_task_runs ADD COLUMN committed_targets VARCHAR(1000);
