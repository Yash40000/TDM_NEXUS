-- Fictional insurance data in an isolated H2 file. This is not a Guidewire schema.
CREATE TABLE IF NOT EXISTS guidewire_demo_installation(version_no INTEGER PRIMARY KEY, installed_at TIMESTAMP NOT NULL);
CREATE SCHEMA IF NOT EXISTS pc;
CREATE SCHEMA IF NOT EXISTS bc;
CREATE SCHEMA IF NOT EXISTS cc;
CREATE SCHEMA IF NOT EXISTS qa_pc;
CREATE SCHEMA IF NOT EXISTS qa_bc;
CREATE SCHEMA IF NOT EXISTS qa_cc;

CREATE TABLE IF NOT EXISTS pc.pc_customer (
 customer_id VARCHAR(40) PRIMARY KEY, party_key VARCHAR(40) NOT NULL UNIQUE,
 full_name VARCHAR(120) NOT NULL, date_of_birth DATE NOT NULL,
 ssn VARCHAR(11) NOT NULL, street_address VARCHAR(160) NOT NULL
);
CREATE TABLE IF NOT EXISTS pc.pc_policy (
 policy_number VARCHAR(40) PRIMARY KEY, customer_id VARCHAR(40) NOT NULL REFERENCES pc.pc_customer(customer_id),
 scenario_code VARCHAR(40) NOT NULL UNIQUE, state_code VARCHAR(2) NOT NULL,
 status VARCHAR(30) NOT NULL, transaction_type VARCHAR(30) NOT NULL,
 effective_date DATE NOT NULL, expiration_date DATE NOT NULL
);
ALTER TABLE pc.pc_policy ADD COLUMN IF NOT EXISTS insurer_name VARCHAR(120);
ALTER TABLE pc.pc_policy ADD COLUMN IF NOT EXISTS program_name VARCHAR(40);
ALTER TABLE pc.pc_policy ADD COLUMN IF NOT EXISTS offering_name VARCHAR(40);
CREATE TABLE IF NOT EXISTS pc.pc_driver (
 driver_id VARCHAR(40) PRIMARY KEY, policy_number VARCHAR(40) NOT NULL REFERENCES pc.pc_policy(policy_number),
 full_name VARCHAR(120) NOT NULL, license_number VARCHAR(40) NOT NULL,
 dui_count INTEGER NOT NULL, latest_conviction_date DATE
);
CREATE TABLE IF NOT EXISTS pc.pc_vehicle (
 vehicle_id VARCHAR(40) PRIMARY KEY, policy_number VARCHAR(40) NOT NULL REFERENCES pc.pc_policy(policy_number),
 vin VARCHAR(17) NOT NULL, model VARCHAR(80) NOT NULL
);
CREATE TABLE IF NOT EXISTS pc.pc_coverage (
 coverage_id VARCHAR(40) PRIMARY KEY, policy_number VARCHAR(40) NOT NULL REFERENCES pc.pc_policy(policy_number),
 coverage_code VARCHAR(30) NOT NULL, limit_description VARCHAR(60) NOT NULL
);
ALTER TABLE pc.pc_coverage ADD COLUMN IF NOT EXISTS coverage_name VARCHAR(100);
CREATE TABLE IF NOT EXISTS bc.bc_account (
 account_id VARCHAR(40) PRIMARY KEY, policy_number VARCHAR(40) NOT NULL UNIQUE,
 party_key VARCHAR(40) NOT NULL, customer_name VARCHAR(120) NOT NULL, status VARCHAR(30) NOT NULL
);
CREATE TABLE IF NOT EXISTS bc.bc_invoice (
 invoice_id VARCHAR(40) PRIMARY KEY, account_id VARCHAR(40) NOT NULL REFERENCES bc.bc_account(account_id),
 due_date DATE NOT NULL, amount DECIMAL(12,2) NOT NULL, status VARCHAR(30) NOT NULL
);
CREATE TABLE IF NOT EXISTS bc.bc_payment (
 payment_id VARCHAR(40) PRIMARY KEY, invoice_id VARCHAR(40) NOT NULL REFERENCES bc.bc_invoice(invoice_id),
 amount DECIMAL(12,2) NOT NULL, status VARCHAR(30) NOT NULL
);
CREATE TABLE IF NOT EXISTS cc.cc_claim (
 claim_number VARCHAR(40) PRIMARY KEY, policy_number VARCHAR(40) NOT NULL,
 party_key VARCHAR(40) NOT NULL, claimant_name VARCHAR(120) NOT NULL,
 status VARCHAR(30) NOT NULL, loss_date DATE NOT NULL
);
CREATE TABLE IF NOT EXISTS cc.cc_exposure (
 exposure_id VARCHAR(40) PRIMARY KEY, claim_number VARCHAR(40) NOT NULL REFERENCES cc.cc_claim(claim_number),
 vehicle_id VARCHAR(40) NOT NULL, reserve_amount DECIMAL(12,2) NOT NULL, status VARCHAR(30) NOT NULL
);
ALTER TABLE cc.cc_exposure ADD COLUMN IF NOT EXISTS exposure_type VARCHAR(40);
CREATE TABLE IF NOT EXISTS cc.cc_check (
 check_id VARCHAR(40) PRIMARY KEY, exposure_id VARCHAR(40) NOT NULL REFERENCES cc.cc_exposure(exposure_id),
 amount DECIMAL(12,2) NOT NULL, status VARCHAR(30) NOT NULL
);
ALTER TABLE cc.cc_check ADD COLUMN IF NOT EXISTS check_type VARCHAR(30);
ALTER TABLE cc.cc_check ADD COLUMN IF NOT EXISTS payment_stage VARCHAR(30);
ALTER TABLE cc.cc_check ADD COLUMN IF NOT EXISTS bank_name VARCHAR(100);
ALTER TABLE cc.cc_check ADD COLUMN IF NOT EXISTS routing_number VARCHAR(9);
ALTER TABLE cc.cc_check ADD COLUMN IF NOT EXISTS frn VARCHAR(40);
ALTER TABLE cc.cc_check ADD COLUMN IF NOT EXISTS bank_account_label VARCHAR(60);
CREATE TABLE IF NOT EXISTS cc.cc_check_event (
 event_id VARCHAR(40) PRIMARY KEY, check_id VARCHAR(40) NOT NULL REFERENCES cc.cc_check(check_id),
 sequence_no INTEGER NOT NULL, status VARCHAR(30) NOT NULL, event_note VARCHAR(160) NOT NULL,
 UNIQUE(check_id, sequence_no)
);
CREATE TABLE IF NOT EXISTS cc.cc_form_request (
 request_id VARCHAR(40) PRIMARY KEY, check_id VARCHAR(40) NOT NULL REFERENCES cc.cc_check(check_id),
 step_number INTEGER NOT NULL, form_code VARCHAR(60) NOT NULL, status VARCHAR(30) NOT NULL
);
CREATE TABLE IF NOT EXISTS cc.cc_financial_escalation (
 job_id VARCHAR(40) PRIMARY KEY, claim_number VARCHAR(40) NOT NULL REFERENCES cc.cc_claim(claim_number),
 status VARCHAR(30) NOT NULL, result_code VARCHAR(60) NOT NULL
);

CREATE TABLE IF NOT EXISTS qa_pc.pc_customer (customer_id VARCHAR(40) PRIMARY KEY, party_key VARCHAR(40) NOT NULL UNIQUE, full_name VARCHAR(120) NOT NULL, date_of_birth DATE NOT NULL, ssn VARCHAR(11) NOT NULL, street_address VARCHAR(160) NOT NULL);
CREATE TABLE IF NOT EXISTS qa_pc.pc_policy (policy_number VARCHAR(40) PRIMARY KEY, customer_id VARCHAR(40) NOT NULL REFERENCES qa_pc.pc_customer(customer_id), scenario_code VARCHAR(40) NOT NULL UNIQUE, state_code VARCHAR(2) NOT NULL, status VARCHAR(30) NOT NULL, transaction_type VARCHAR(30) NOT NULL, effective_date DATE NOT NULL, expiration_date DATE NOT NULL);
ALTER TABLE qa_pc.pc_policy ADD COLUMN IF NOT EXISTS insurer_name VARCHAR(120);
ALTER TABLE qa_pc.pc_policy ADD COLUMN IF NOT EXISTS program_name VARCHAR(40);
ALTER TABLE qa_pc.pc_policy ADD COLUMN IF NOT EXISTS offering_name VARCHAR(40);
CREATE TABLE IF NOT EXISTS qa_pc.pc_driver (driver_id VARCHAR(40) PRIMARY KEY, policy_number VARCHAR(40) NOT NULL REFERENCES qa_pc.pc_policy(policy_number), full_name VARCHAR(120) NOT NULL, license_number VARCHAR(40) NOT NULL, dui_count INTEGER NOT NULL, latest_conviction_date DATE);
CREATE TABLE IF NOT EXISTS qa_pc.pc_vehicle (vehicle_id VARCHAR(40) PRIMARY KEY, policy_number VARCHAR(40) NOT NULL REFERENCES qa_pc.pc_policy(policy_number), vin VARCHAR(17) NOT NULL, model VARCHAR(80) NOT NULL);
CREATE TABLE IF NOT EXISTS qa_pc.pc_coverage (coverage_id VARCHAR(40) PRIMARY KEY, policy_number VARCHAR(40) NOT NULL REFERENCES qa_pc.pc_policy(policy_number), coverage_code VARCHAR(30) NOT NULL, limit_description VARCHAR(60) NOT NULL);
ALTER TABLE qa_pc.pc_coverage ADD COLUMN IF NOT EXISTS coverage_name VARCHAR(100);
CREATE TABLE IF NOT EXISTS qa_bc.bc_account (account_id VARCHAR(40) PRIMARY KEY, policy_number VARCHAR(40) NOT NULL UNIQUE, party_key VARCHAR(40) NOT NULL, customer_name VARCHAR(120) NOT NULL, status VARCHAR(30) NOT NULL);
CREATE TABLE IF NOT EXISTS qa_bc.bc_invoice (invoice_id VARCHAR(40) PRIMARY KEY, account_id VARCHAR(40) NOT NULL REFERENCES qa_bc.bc_account(account_id), due_date DATE NOT NULL, amount DECIMAL(12,2) NOT NULL, status VARCHAR(30) NOT NULL);
CREATE TABLE IF NOT EXISTS qa_bc.bc_payment (payment_id VARCHAR(40) PRIMARY KEY, invoice_id VARCHAR(40) NOT NULL REFERENCES qa_bc.bc_invoice(invoice_id), amount DECIMAL(12,2) NOT NULL, status VARCHAR(30) NOT NULL);
CREATE TABLE IF NOT EXISTS qa_cc.cc_claim (claim_number VARCHAR(40) PRIMARY KEY, policy_number VARCHAR(40) NOT NULL, party_key VARCHAR(40) NOT NULL, claimant_name VARCHAR(120) NOT NULL, status VARCHAR(30) NOT NULL, loss_date DATE NOT NULL);
CREATE TABLE IF NOT EXISTS qa_cc.cc_exposure (exposure_id VARCHAR(40) PRIMARY KEY, claim_number VARCHAR(40) NOT NULL REFERENCES qa_cc.cc_claim(claim_number), vehicle_id VARCHAR(40) NOT NULL, reserve_amount DECIMAL(12,2) NOT NULL, status VARCHAR(30) NOT NULL);
ALTER TABLE qa_cc.cc_exposure ADD COLUMN IF NOT EXISTS exposure_type VARCHAR(40);
CREATE TABLE IF NOT EXISTS qa_cc.cc_check (check_id VARCHAR(40) PRIMARY KEY, exposure_id VARCHAR(40) NOT NULL REFERENCES qa_cc.cc_exposure(exposure_id), amount DECIMAL(12,2) NOT NULL, status VARCHAR(30) NOT NULL);
ALTER TABLE qa_cc.cc_check ADD COLUMN IF NOT EXISTS check_type VARCHAR(30);
ALTER TABLE qa_cc.cc_check ADD COLUMN IF NOT EXISTS payment_stage VARCHAR(30);
ALTER TABLE qa_cc.cc_check ADD COLUMN IF NOT EXISTS bank_name VARCHAR(100);
ALTER TABLE qa_cc.cc_check ADD COLUMN IF NOT EXISTS routing_number VARCHAR(9);
ALTER TABLE qa_cc.cc_check ADD COLUMN IF NOT EXISTS frn VARCHAR(40);
ALTER TABLE qa_cc.cc_check ADD COLUMN IF NOT EXISTS bank_account_label VARCHAR(60);
CREATE TABLE IF NOT EXISTS qa_cc.cc_check_event (event_id VARCHAR(40) PRIMARY KEY, check_id VARCHAR(40) NOT NULL REFERENCES qa_cc.cc_check(check_id), sequence_no INTEGER NOT NULL, status VARCHAR(30) NOT NULL, event_note VARCHAR(160) NOT NULL, UNIQUE(check_id, sequence_no));
CREATE TABLE IF NOT EXISTS qa_cc.cc_form_request (request_id VARCHAR(40) PRIMARY KEY, check_id VARCHAR(40) NOT NULL REFERENCES qa_cc.cc_check(check_id), step_number INTEGER NOT NULL, form_code VARCHAR(60) NOT NULL, status VARCHAR(30) NOT NULL);
CREATE TABLE IF NOT EXISTS qa_cc.cc_financial_escalation (job_id VARCHAR(40) PRIMARY KEY, claim_number VARCHAR(40) NOT NULL REFERENCES qa_cc.cc_claim(claim_number), status VARCHAR(30) NOT NULL, result_code VARCHAR(60) NOT NULL);

-- Keep the target structurally credible: copied rows retain keys and local dependencies.
-- Cross-application links are governed by Entity Architecture and checked by the demo proof.


CREATE USER IF NOT EXISTS guidewire_demo_reader PASSWORD 'fictional-guidewire-demo-only';
GRANT SELECT ON pc.pc_customer, pc.pc_policy, pc.pc_driver, pc.pc_vehicle, pc.pc_coverage TO guidewire_demo_reader;
GRANT SELECT ON bc.bc_account, bc.bc_invoice, bc.bc_payment TO guidewire_demo_reader;
GRANT SELECT ON cc.cc_claim, cc.cc_exposure, cc.cc_check TO guidewire_demo_reader;
GRANT SELECT ON cc.cc_check_event, cc.cc_form_request, cc.cc_financial_escalation TO guidewire_demo_reader;
