-- Adoption is explicit: an environment cannot be guessed from a legacy text label.
CREATE TABLE tdm_task_adoptions (
 engine VARCHAR(30) NOT NULL,
 reference_id VARCHAR(100) NOT NULL,
 owner_user_id BIGINT NOT NULL REFERENCES forge_users(id),
 task_id VARCHAR(36) NOT NULL REFERENCES tdm_tasks(id),
 adopted_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY(engine,reference_id,owner_user_id)
);
CREATE TABLE tdm_task_recoveries (
 id VARCHAR(36) PRIMARY KEY,
 task_run_id VARCHAR(36) NOT NULL REFERENCES tdm_task_runs(id),
 hook_ordinal INTEGER,
 previous_status VARCHAR(40) NOT NULL,
 resolution VARCHAR(40) NOT NULL,
 evidence VARCHAR(2000) NOT NULL,
 resolved_by BIGINT NOT NULL REFERENCES forge_users(id),
 resolved_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE tdm_pipeline_runs (
 id VARCHAR(36) PRIMARY KEY,
 workflow_id BIGINT NOT NULL,
 owner_user_id BIGINT NOT NULL,
 environment_id BIGINT NOT NULL REFERENCES tdm_environments(id),
 environment_revision INTEGER NOT NULL,
 row_limit INTEGER NOT NULL,
 status VARCHAR(40) NOT NULL,
 steps_json TEXT NOT NULL,
 result_json TEXT NOT NULL,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE be_parameter_acquisitions (
 id VARCHAR(36) PRIMARY KEY,
 entity_id BIGINT NOT NULL REFERENCES business_entities(id),
 requested_by BIGINT NOT NULL REFERENCES forge_users(id),
 status VARCHAR(40) NOT NULL,
 policy_id BIGINT NOT NULL,
 entity_limit INTEGER NOT NULL,
 captured_count INTEGER NOT NULL DEFAULT 0,
 failed_count INTEGER NOT NULL DEFAULT 0,
 message VARCHAR(2000),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX ix_parameter_acquisition_owner ON be_parameter_acquisitions(entity_id,requested_by,created_at);
CREATE INDEX ix_parameter_instance_version ON be_parameter_values(instance_id,version_no,member_id,row_no);
CREATE INDEX ix_task_run_monitor ON tdm_task_runs(status,updated_at);
CREATE TABLE tdm_indexed_task_steps (
 task_run_id VARCHAR(36) NOT NULL REFERENCES tdm_task_runs(id),
 instance_id BIGINT NOT NULL REFERENCES be_entity_instances(id),
 version_no INTEGER NOT NULL,
 preview_run_id BIGINT,
 engine_run_id BIGINT,
 status VARCHAR(40) NOT NULL,
 PRIMARY KEY(task_run_id,instance_id)
);
