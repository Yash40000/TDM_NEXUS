CREATE TABLE tdm_tasks (
 id VARCHAR(36) PRIMARY KEY,
 name VARCHAR(200) NOT NULL,
 task_type VARCHAR(30) NOT NULL,
 engine VARCHAR(30) NOT NULL,
 reference_id VARCHAR(100),
 entity_id BIGINT REFERENCES business_entities(id),
 environment_id BIGINT REFERENCES tdm_environments(id),
 owner_user_id BIGINT NOT NULL REFERENCES forge_users(id),
 config_json TEXT NOT NULL,
 hooks_json TEXT NOT NULL,
 revision INTEGER NOT NULL DEFAULT 1,
 schedule_cron VARCHAR(100),
 schedule_zone VARCHAR(100),
 next_run_at TIMESTAMP WITH TIME ZONE,
 busy_run_id VARCHAR(36),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE tdm_task_runs (
 id VARCHAR(36) PRIMARY KEY,
 task_id VARCHAR(36) NOT NULL REFERENCES tdm_tasks(id),
 task_revision INTEGER NOT NULL,
 requested_by BIGINT NOT NULL REFERENCES forge_users(id),
 request_key VARCHAR(100) NOT NULL,
 status VARCHAR(40) NOT NULL,
 engine VARCHAR(30) NOT NULL,
 engine_run_id VARCHAR(100),
 config_json TEXT NOT NULL,
 hooks_json TEXT NOT NULL,
 result_json TEXT,
 message VARCHAR(2000),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(task_id,request_key)
);
CREATE TABLE tdm_task_hook_runs (
 id VARCHAR(36) PRIMARY KEY,
 task_run_id VARCHAR(36) NOT NULL REFERENCES tdm_task_runs(id),
 ordinal_no INTEGER NOT NULL,
 kind VARCHAR(30) NOT NULL,
 status VARCHAR(40) NOT NULL,
 reference_id VARCHAR(100),
 message VARCHAR(2000),
 updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(task_run_id,ordinal_no)
);
