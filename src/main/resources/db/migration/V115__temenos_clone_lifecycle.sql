CREATE TABLE temenos_clone_environment (
    id VARCHAR(36) PRIMARY KEY,
    owner_user_id BIGINT NOT NULL,
    delivery_plan_id VARCHAR(36) NOT NULL UNIQUE,
    name VARCHAR(120) NOT NULL,
    current_execution_id VARCHAR(36) NOT NULL,
    status VARCHAR(24) NOT NULL,
    active_operation_id VARCHAR(36),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE TABLE temenos_clone_bookmark (
    id VARCHAR(36) PRIMARY KEY,
    clone_id VARCHAR(36) NOT NULL REFERENCES temenos_clone_environment(id),
    execution_id VARCHAR(36) NOT NULL,
    name VARCHAR(120) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE TABLE temenos_clone_operation (
    id VARCHAR(36) PRIMARY KEY,
    clone_id VARCHAR(36) NOT NULL REFERENCES temenos_clone_environment(id),
    before_execution_id VARCHAR(36) NOT NULL,
    after_execution_id VARCHAR(36) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    status VARCHAR(24) NOT NULL,
    message VARCHAR(600) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
-- Hold exact frozen evidence while its clone is reserved. Released clones retain
-- metadata history, but their payloads return to normal 45-day expiry.
CREATE TABLE temenos_snapshot_hold (
    clone_id VARCHAR(36) NOT NULL REFERENCES temenos_clone_environment(id),
    execution_id VARCHAR(36) NOT NULL REFERENCES temenos_execution(id),
    PRIMARY KEY(clone_id,execution_id)
);
-- Scope deliberately ignores connection aliases: identical schema/table names
-- conflict even on different registrations. This is conservative, not global DB identity discovery.
CREATE TABLE temenos_target_mutex (scope_key VARCHAR(64) PRIMARY KEY);
CREATE TABLE temenos_target_reservation (
    scope_key VARCHAR(64) PRIMARY KEY,
    clone_id VARCHAR(36) NOT NULL REFERENCES temenos_clone_environment(id)
);
CREATE INDEX ix_temenos_environment_owner ON temenos_clone_environment(owner_user_id,created_at);
CREATE INDEX ix_temenos_bookmark_clone ON temenos_clone_bookmark(clone_id,created_at);
CREATE INDEX ix_temenos_operation_clone ON temenos_clone_operation(clone_id,created_at);
CREATE INDEX ix_temenos_snapshot_hold_execution ON temenos_snapshot_hold(execution_id);
