-- Durable encrypted exports. These tables do not grant access to any application database.
CREATE TABLE temenos_execution (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    owner_user_id BIGINT NOT NULL,
    source_id BIGINT NOT NULL,
    name VARCHAR(120) NOT NULL,
    status VARCHAR(20) NOT NULL,
    delivery_state VARCHAR(20) NOT NULL DEFAULT 'NONE',
    previous_execution_id VARCHAR(36),
    attempt INTEGER NOT NULL,
    key_salt VARCHAR(32) NOT NULL,
    manifest_cipher TEXT,
    manifest_iv VARCHAR(24),
    record_count INTEGER NOT NULL DEFAULT 0,
    staged_records INTEGER NOT NULL DEFAULT 0,
    chunk_count INTEGER NOT NULL DEFAULT 0,
    failure_code VARCHAR(40),
    message VARCHAR(500),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    finished_at TIMESTAMP WITH TIME ZONE,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    delivery_instance VARCHAR(36),
    delivery_lease_until TIMESTAMP WITH TIME ZONE,
    CONSTRAINT ck_temenos_execution_status CHECK (status IN ('QUEUED','RUNNING','STAGING','READY','FAILED','CANCELLED')),
    CONSTRAINT ck_temenos_delivery_state CHECK (delivery_state IN ('NONE','LOADING','COMMITTED','ROLLED_BACK','UNCERTAIN'))
);
CREATE INDEX ix_temenos_execution_owner ON temenos_execution(owner_user_id,created_at);
CREATE INDEX ix_temenos_execution_expiry ON temenos_execution(expires_at);
CREATE TABLE temenos_execution_chunk (
    execution_id VARCHAR(36) NOT NULL REFERENCES temenos_execution(id) ON DELETE CASCADE,
    chunk_index INTEGER NOT NULL,
    first_record INTEGER NOT NULL,
    record_count INTEGER NOT NULL,
    cipher_text TEXT NOT NULL,
    iv VARCHAR(24) NOT NULL,
    PRIMARY KEY(execution_id,chunk_index)
);
-- One extraction/staging worker across application instances, with a fenced renewable lease.
CREATE TABLE temenos_execution_slot (
    slot_id INTEGER PRIMARY KEY,
    execution_id VARCHAR(36),
    lease_until TIMESTAMP WITH TIME ZONE,
    CONSTRAINT ck_temenos_execution_slot CHECK (slot_id=1)
);
INSERT INTO temenos_execution_slot(slot_id,execution_id,lease_until) VALUES(1,NULL,NULL);
