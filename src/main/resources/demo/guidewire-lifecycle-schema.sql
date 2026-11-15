-- Separate fictional application transaction history. It does not alter source or QA TDM rows.
CREATE TABLE IF NOT EXISTS guidewire_lifecycle_run (
    id VARCHAR(36) PRIMARY KEY,
    scenario_code VARCHAR(8) NOT NULL,
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    executed_at TIMESTAMP,
    run_json CLOB NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_guidewire_lifecycle_created
    ON guidewire_lifecycle_run(created_at);
