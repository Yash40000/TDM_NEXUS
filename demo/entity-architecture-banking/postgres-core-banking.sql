\set ON_ERROR_STOP on

-- ForgeTDM cross-engine Entity Architecture demo: PostgreSQL core banking.
-- Target database: sourcedb
-- Owned scope: schema ftdm_bank_core only.
-- This script never drops an object. Re-running it reconciles only the fixed
-- deterministic demo rows below by primary key.

BEGIN;

CREATE SCHEMA IF NOT EXISTS ftdm_bank_core AUTHORIZATION CURRENT_USER;
SET LOCAL search_path TO ftdm_bank_core, public;

CREATE TABLE IF NOT EXISTS customers (
    customer_id       bigint PRIMARY KEY,
    customer_no       varchar(20) NOT NULL UNIQUE,
    first_name        varchar(60) NOT NULL,
    last_name         varchar(60) NOT NULL,
    date_of_birth     date NOT NULL,
    tax_identifier    varchar(20) NOT NULL UNIQUE,
    email_address     varchar(160) NOT NULL,
    mobile_phone      varchar(24) NOT NULL,
    customer_status   varchar(20) NOT NULL,
    created_at        timestamptz NOT NULL,
    updated_at        timestamptz NOT NULL,
    CONSTRAINT ck_ftdm_customer_status
        CHECK (customer_status IN ('ACTIVE', 'RESTRICTED', 'DORMANT', 'CLOSED'))
);

CREATE TABLE IF NOT EXISTS accounts (
    account_id        bigint PRIMARY KEY,
    customer_id       bigint NOT NULL,
    account_no        varchar(24) NOT NULL UNIQUE,
    account_type      varchar(20) NOT NULL,
    currency_code     char(3) NOT NULL,
    ledger_balance    numeric(16,2) NOT NULL,
    available_balance numeric(16,2) NOT NULL,
    account_status    varchar(20) NOT NULL,
    opened_on         date NOT NULL,
    CONSTRAINT fk_ftdm_accounts_customer
        FOREIGN KEY (customer_id) REFERENCES customers(customer_id),
    CONSTRAINT ck_ftdm_account_type
        CHECK (account_type IN ('CHECKING', 'SAVINGS', 'MONEY_MARKET')),
    CONSTRAINT ck_ftdm_account_status
        CHECK (account_status IN ('OPEN', 'DORMANT', 'FROZEN', 'CLOSED'))
);

CREATE TABLE IF NOT EXISTS account_transactions (
    transaction_id    bigint PRIMARY KEY,
    account_id        bigint NOT NULL,
    transaction_ref   varchar(32) NOT NULL UNIQUE,
    transaction_ts    timestamptz NOT NULL,
    transaction_type  varchar(20) NOT NULL,
    amount             numeric(14,2) NOT NULL,
    currency_code      char(3) NOT NULL,
    merchant_name      varchar(120),
    channel            varchar(20) NOT NULL,
    transaction_status varchar(20) NOT NULL,
    CONSTRAINT fk_ftdm_tx_account
        FOREIGN KEY (account_id) REFERENCES accounts(account_id),
    CONSTRAINT ck_ftdm_tx_type
        CHECK (transaction_type IN ('DEBIT', 'CREDIT', 'TRANSFER', 'FEE', 'ACH')),
    CONSTRAINT ck_ftdm_tx_status
        CHECK (transaction_status IN ('PENDING', 'POSTED', 'REVERSED', 'DECLINED'))
);

CREATE TABLE IF NOT EXISTS loans (
    loan_id                 bigint PRIMARY KEY,
    customer_id             bigint NOT NULL,
    disbursement_account_id bigint NOT NULL,
    loan_no                 varchar(24) NOT NULL UNIQUE,
    loan_type               varchar(20) NOT NULL,
    principal_amount        numeric(16,2) NOT NULL,
    outstanding_amount      numeric(16,2) NOT NULL,
    interest_rate           numeric(7,4) NOT NULL,
    originated_on           date NOT NULL,
    maturity_on             date NOT NULL,
    loan_status             varchar(20) NOT NULL,
    CONSTRAINT fk_ftdm_loans_customer
        FOREIGN KEY (customer_id) REFERENCES customers(customer_id),
    CONSTRAINT fk_ftdm_loans_account
        FOREIGN KEY (disbursement_account_id) REFERENCES accounts(account_id),
    CONSTRAINT ck_ftdm_loan_type
        CHECK (loan_type IN ('MORTGAGE', 'AUTO', 'PERSONAL', 'HELOC')),
    CONSTRAINT ck_ftdm_loan_status
        CHECK (loan_status IN ('ACTIVE', 'PAID', 'DELINQUENT', 'CLOSED')),
    CONSTRAINT ck_ftdm_loan_dates
        CHECK (maturity_on >= originated_on)
);

CREATE TABLE IF NOT EXISTS loan_payments (
    payment_id        bigint PRIMARY KEY,
    loan_id           bigint NOT NULL,
    from_account_id   bigint NOT NULL,
    payment_ref       varchar(32) NOT NULL UNIQUE,
    payment_ts        timestamptz NOT NULL,
    principal_paid    numeric(14,2) NOT NULL,
    interest_paid     numeric(14,2) NOT NULL,
    payment_status    varchar(20) NOT NULL,
    CONSTRAINT fk_ftdm_payment_loan
        FOREIGN KEY (loan_id) REFERENCES loans(loan_id),
    CONSTRAINT fk_ftdm_payment_account
        FOREIGN KEY (from_account_id) REFERENCES accounts(account_id),
    CONSTRAINT ck_ftdm_payment_status
        CHECK (payment_status IN ('SCHEDULED', 'POSTED', 'RETURNED'))
);

CREATE INDEX IF NOT EXISTS ix_ftdm_accounts_customer
    ON accounts(customer_id);
CREATE INDEX IF NOT EXISTS ix_ftdm_tx_account_time
    ON account_transactions(account_id, transaction_ts);
CREATE INDEX IF NOT EXISTS ix_ftdm_loans_customer
    ON loans(customer_id);
CREATE INDEX IF NOT EXISTS ix_ftdm_loans_account
    ON loans(disbursement_account_id);
CREATE INDEX IF NOT EXISTS ix_ftdm_payments_loan_time
    ON loan_payments(loan_id, payment_ts);
CREATE INDEX IF NOT EXISTS ix_ftdm_payments_account
    ON loan_payments(from_account_id);

COMMENT ON SCHEMA ftdm_bank_core IS
    'Isolated ForgeTDM Entity Architecture cross-engine demo schema';
COMMENT ON COLUMN customers.customer_no IS
    'Stable business key matching FTDM_BANK_CARDS.CARD_CUSTOMERS.CORE_CUSTOMER_NO';
COMMENT ON COLUMN accounts.account_no IS
    'Stable business key matching Oracle CORE_ACCOUNT_NO and SOURCE_ACCOUNT_NO columns';

INSERT INTO customers (
    customer_id, customer_no, first_name, last_name, date_of_birth,
    tax_identifier, email_address, mobile_phone, customer_status,
    created_at, updated_at
) VALUES
    (1001, 'CUST-000001', 'Aisha',  'Khan',    DATE '1988-02-14', '999-10-0001', 'aisha.khan@example.test',   '+1-212-555-0101', 'ACTIVE',
     TIMESTAMPTZ '2024-01-15 09:00:00+00', TIMESTAMPTZ '2026-07-01 15:30:00+00'),
    (1002, 'CUST-000002', 'Marcus', 'Chen',    DATE '1979-09-03', '999-10-0002', 'marcus.chen@example.test',  '+1-415-555-0102', 'ACTIVE',
     TIMESTAMPTZ '2024-02-20 10:00:00+00', TIMESTAMPTZ '2026-07-02 14:15:00+00'),
    (1003, 'CUST-000003', 'Sofia',  'Ramirez', DATE '1992-11-28', '999-10-0003', 'sofia.ramirez@example.test','+1-305-555-0103', 'RESTRICTED',
     TIMESTAMPTZ '2024-03-25 11:00:00+00', TIMESTAMPTZ '2026-07-03 16:45:00+00')
ON CONFLICT (customer_id) DO UPDATE SET
    customer_no = EXCLUDED.customer_no,
    first_name = EXCLUDED.first_name,
    last_name = EXCLUDED.last_name,
    date_of_birth = EXCLUDED.date_of_birth,
    tax_identifier = EXCLUDED.tax_identifier,
    email_address = EXCLUDED.email_address,
    mobile_phone = EXCLUDED.mobile_phone,
    customer_status = EXCLUDED.customer_status,
    created_at = EXCLUDED.created_at,
    updated_at = EXCLUDED.updated_at;

INSERT INTO accounts (
    account_id, customer_id, account_no, account_type, currency_code,
    ledger_balance, available_balance, account_status, opened_on
) VALUES
    (2001, 1001, 'ACCT-CHK-000001', 'CHECKING', 'USD',  8240.35,  7990.35, 'OPEN', DATE '2021-04-12'),
    (2002, 1001, 'ACCT-SAV-000002', 'SAVINGS',  'USD', 18250.00, 18250.00, 'OPEN', DATE '2022-08-18'),
    (2003, 1002, 'ACCT-CHK-000003', 'CHECKING', 'USD',  4325.70,  4010.20, 'OPEN', DATE '2020-06-03'),
    (2004, 1003, 'ACCT-SAV-000004', 'SAVINGS',  'USD', 11990.10, 11990.10, 'FROZEN', DATE '2023-01-24')
ON CONFLICT (account_id) DO UPDATE SET
    customer_id = EXCLUDED.customer_id,
    account_no = EXCLUDED.account_no,
    account_type = EXCLUDED.account_type,
    currency_code = EXCLUDED.currency_code,
    ledger_balance = EXCLUDED.ledger_balance,
    available_balance = EXCLUDED.available_balance,
    account_status = EXCLUDED.account_status,
    opened_on = EXCLUDED.opened_on;

INSERT INTO account_transactions (
    transaction_id, account_id, transaction_ref, transaction_ts,
    transaction_type, amount, currency_code, merchant_name, channel,
    transaction_status
) VALUES
    (3001, 2001, 'CORE-TXN-000001', TIMESTAMPTZ '2026-07-15 13:12:00+00', 'DEBIT',    84.27, 'USD', 'Metro Market',    'CARD',   'POSTED'),
    (3002, 2001, 'CORE-TXN-000002', TIMESTAMPTZ '2026-07-16 09:00:00+00', 'CREDIT', 2450.00, 'USD', 'Payroll Deposit', 'ACH',    'POSTED'),
    (3003, 2003, 'CORE-TXN-000003', TIMESTAMPTZ '2026-07-16 18:43:00+00', 'DEBIT',   125.40, 'USD', 'Northwind Fuel',  'MOBILE', 'POSTED'),
    (3004, 2004, 'CORE-TXN-000004', TIMESTAMPTZ '2026-07-17 08:15:00+00', 'TRANSFER',500.00, 'USD', 'Internal Transfer','ONLINE', 'PENDING')
ON CONFLICT (transaction_id) DO UPDATE SET
    account_id = EXCLUDED.account_id,
    transaction_ref = EXCLUDED.transaction_ref,
    transaction_ts = EXCLUDED.transaction_ts,
    transaction_type = EXCLUDED.transaction_type,
    amount = EXCLUDED.amount,
    currency_code = EXCLUDED.currency_code,
    merchant_name = EXCLUDED.merchant_name,
    channel = EXCLUDED.channel,
    transaction_status = EXCLUDED.transaction_status;

INSERT INTO loans (
    loan_id, customer_id, disbursement_account_id, loan_no, loan_type,
    principal_amount, outstanding_amount, interest_rate, originated_on,
    maturity_on, loan_status
) VALUES
    (4001, 1001, 2001, 'LOAN-AUTO-000001', 'AUTO',     32000.00, 18420.55, 5.2500, DATE '2024-02-01', DATE '2029-02-01', 'ACTIVE'),
    (4002, 1002, 2003, 'LOAN-PERS-000002', 'PERSONAL', 15000.00,  9875.20, 7.1250, DATE '2025-01-10', DATE '2028-01-10', 'ACTIVE')
ON CONFLICT (loan_id) DO UPDATE SET
    customer_id = EXCLUDED.customer_id,
    disbursement_account_id = EXCLUDED.disbursement_account_id,
    loan_no = EXCLUDED.loan_no,
    loan_type = EXCLUDED.loan_type,
    principal_amount = EXCLUDED.principal_amount,
    outstanding_amount = EXCLUDED.outstanding_amount,
    interest_rate = EXCLUDED.interest_rate,
    originated_on = EXCLUDED.originated_on,
    maturity_on = EXCLUDED.maturity_on,
    loan_status = EXCLUDED.loan_status;

INSERT INTO loan_payments (
    payment_id, loan_id, from_account_id, payment_ref, payment_ts,
    principal_paid, interest_paid, payment_status
) VALUES
    (5001, 4001, 2001, 'LOAN-PMT-000001', TIMESTAMPTZ '2026-06-01 12:00:00+00', 485.20, 82.15, 'POSTED'),
    (5002, 4001, 2001, 'LOAN-PMT-000002', TIMESTAMPTZ '2026-07-01 12:00:00+00', 487.32, 80.03, 'POSTED'),
    (5003, 4002, 2003, 'LOAN-PMT-000003', TIMESTAMPTZ '2026-07-10 12:00:00+00', 395.00, 58.40, 'POSTED')
ON CONFLICT (payment_id) DO UPDATE SET
    loan_id = EXCLUDED.loan_id,
    from_account_id = EXCLUDED.from_account_id,
    payment_ref = EXCLUDED.payment_ref,
    payment_ts = EXCLUDED.payment_ts,
    principal_paid = EXCLUDED.principal_paid,
    interest_paid = EXCLUDED.interest_paid,
    payment_status = EXCLUDED.payment_status;

COMMIT;

SELECT 'ftdm_bank_core.customers' AS table_name, count(*) AS row_count FROM ftdm_bank_core.customers
UNION ALL
SELECT 'ftdm_bank_core.accounts', count(*) FROM ftdm_bank_core.accounts
UNION ALL
SELECT 'ftdm_bank_core.account_transactions', count(*) FROM ftdm_bank_core.account_transactions
UNION ALL
SELECT 'ftdm_bank_core.loans', count(*) FROM ftdm_bank_core.loans
UNION ALL
SELECT 'ftdm_bank_core.loan_payments', count(*) FROM ftdm_bank_core.loan_payments
ORDER BY table_name;
