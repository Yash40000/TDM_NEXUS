CREATE TABLE scenario_data_setup (
    data_run_id VARCHAR(36) PRIMARY KEY REFERENCES scenario_data_run(id),
    flow_run_id VARCHAR(36) NOT NULL,
    owner_user_id BIGINT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
