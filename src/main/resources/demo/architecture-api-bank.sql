-- Idempotent schema for a separate embedded H2 database, never the metadata database.
CREATE TABLE IF NOT EXISTS api_flow_demo_customer (
 id VARCHAR(64) PRIMARY KEY, external_ref VARCHAR(120) NOT NULL UNIQUE,
 name VARCHAR(120) NOT NULL, created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 fixture BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE TABLE IF NOT EXISTS api_flow_demo_account (
 id VARCHAR(64) PRIMARY KEY, external_ref VARCHAR(120) NOT NULL UNIQUE,
 customer_id VARCHAR(64) NOT NULL REFERENCES api_flow_demo_customer(id),
 currency VARCHAR(3) NOT NULL, created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 fixture BOOLEAN NOT NULL DEFAULT FALSE, UNIQUE(id, customer_id)
);
CREATE TABLE IF NOT EXISTS api_flow_demo_card (
 id VARCHAR(64) PRIMARY KEY, external_ref VARCHAR(120) NOT NULL UNIQUE,
 account_id VARCHAR(64) NOT NULL, customer_id VARCHAR(64) NOT NULL REFERENCES api_flow_demo_customer(id),
 status VARCHAR(10) NOT NULL CHECK(status IN ('ACTIVE','FAILED')),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL, fixture BOOLEAN NOT NULL DEFAULT FALSE,
 FOREIGN KEY(account_id, customer_id) REFERENCES api_flow_demo_account(id, customer_id)
);
CREATE INDEX IF NOT EXISTS ix_api_flow_demo_card_filter ON api_flow_demo_card(status, created_at, id);
CREATE TABLE IF NOT EXISTS api_flow_demo_idempotency (
 endpoint VARCHAR(40) NOT NULL, key_hash VARCHAR(64) NOT NULL, request_hash VARCHAR(64) NOT NULL,
 response_status INTEGER NOT NULL, response_body VARCHAR(4096) NOT NULL,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL, PRIMARY KEY(endpoint, key_hash)
);
CREATE USER IF NOT EXISTS demo_reader PASSWORD 'fictional-demo-read-only';
GRANT SELECT ON api_flow_demo_customer, api_flow_demo_account, api_flow_demo_card TO demo_reader;
-- Used only by reviewed QA generation into this separate fictional database.
CREATE USER IF NOT EXISTS demo_writer PASSWORD 'fictional-demo-reviewed-writes';
GRANT SELECT, INSERT ON api_flow_demo_customer, api_flow_demo_account, api_flow_demo_card TO demo_writer;
