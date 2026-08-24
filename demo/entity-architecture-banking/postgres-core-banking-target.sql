\set ON_ERROR_STOP on

-- Empty PostgreSQL target for the ForgeTDM cross-engine banking demo.
-- Target database: targetdb
-- Owned scope: schema ftdm_bank_core_tgt only.
-- This script never drops, truncates, or deletes an object or row.

BEGIN;

DO $collision_guard$
DECLARE
    l_relation_count integer;
    l_marker_count   integer;
BEGIN
    IF EXISTS (
        SELECT 1
          FROM pg_namespace
         WHERE nspname = 'ftdm_bank_core_tgt'
    ) THEN
        SELECT count(*)
          INTO l_relation_count
          FROM pg_class c
          JOIN pg_namespace n ON n.oid = c.relnamespace
         WHERE n.nspname = 'ftdm_bank_core_tgt'
           AND c.relkind IN ('r', 'p');

        IF to_regclass('ftdm_bank_core_tgt.ftdm_demo_metadata') IS NULL THEN
            IF l_relation_count > 0 THEN
                RAISE EXCEPTION
                    'Collision guard: schema ftdm_bank_core_tgt owns tables but is not marked as this ForgeTDM target demo';
            END IF;
        ELSE
            EXECUTE
                'SELECT count(*) FROM ftdm_bank_core_tgt.ftdm_demo_metadata ' ||
                'WHERE demo_id = ''FORGETDM_ENTITY_ARCH_BANKING_TARGET_V1'' AND demo_version = 1'
                INTO l_marker_count;

            IF l_marker_count <> 1 THEN
                RAISE EXCEPTION
                    'Collision guard: ftdm_bank_core_tgt.ftdm_demo_metadata does not identify the expected target demo';
            END IF;
        END IF;
    END IF;
END
$collision_guard$;

CREATE SCHEMA IF NOT EXISTS ftdm_bank_core_tgt AUTHORIZATION CURRENT_USER;
SET LOCAL search_path TO ftdm_bank_core_tgt, public;

CREATE TABLE IF NOT EXISTS ftdm_demo_metadata (
    demo_id       varchar(80) PRIMARY KEY,
    demo_version  integer NOT NULL,
    created_at    timestamptz NOT NULL
);

INSERT INTO ftdm_demo_metadata (demo_id, demo_version, created_at)
VALUES (
    'FORGETDM_ENTITY_ARCH_BANKING_TARGET_V1',
    1,
    TIMESTAMPTZ '2026-08-22 00:00:00+00'
)
ON CONFLICT (demo_id) DO NOTHING;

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
    transaction_id     bigint PRIMARY KEY,
    account_id         bigint NOT NULL,
    transaction_ref    varchar(32) NOT NULL UNIQUE,
    transaction_ts     timestamptz NOT NULL,
    transaction_type   varchar(20) NOT NULL,
    amount              numeric(14,2) NOT NULL,
    currency_code       char(3) NOT NULL,
    merchant_name       varchar(120),
    channel             varchar(20) NOT NULL,
    transaction_status  varchar(20) NOT NULL,
    CONSTRAINT fk_ftdm_tx_account
        FOREIGN KEY (account_id) REFERENCES accounts(account_id),
    CONSTRAINT ck_ftdm_tx_type
        CHECK (transaction_type IN ('DEBIT', 'CREDIT', 'TRANSFER', 'FEE', 'ACH')),
    CONSTRAINT ck_ftdm_tx_status
        CHECK (transaction_status IN ('PENDING', 'POSTED', 'REVERSED', 'DECLINED'))
);

CREATE TABLE IF NOT EXISTS loans (
    loan_id                  bigint PRIMARY KEY,
    customer_id              bigint NOT NULL,
    disbursement_account_id  bigint NOT NULL,
    loan_no                  varchar(24) NOT NULL UNIQUE,
    loan_type                varchar(20) NOT NULL,
    principal_amount         numeric(16,2) NOT NULL,
    outstanding_amount       numeric(16,2) NOT NULL,
    interest_rate            numeric(7,4) NOT NULL,
    originated_on            date NOT NULL,
    maturity_on              date NOT NULL,
    loan_status              varchar(20) NOT NULL,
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

COMMENT ON SCHEMA ftdm_bank_core_tgt IS
    'Empty isolated ForgeTDM Entity Architecture PostgreSQL target schema';
COMMENT ON COLUMN customers.customer_no IS
    'Target representation of the stable cross-application customer business key';
COMMENT ON COLUMN accounts.account_no IS
    'Target representation of the stable cross-application account business key';

COMMIT;

-- A new target reports zero for all five business tables. A rerun preserves any
-- rows that ForgeTDM has already provisioned and reports their current counts.
SELECT 'ftdm_bank_core_tgt.customers' AS table_name, count(*) AS row_count
  FROM ftdm_bank_core_tgt.customers
UNION ALL
SELECT 'ftdm_bank_core_tgt.accounts', count(*)
  FROM ftdm_bank_core_tgt.accounts
UNION ALL
SELECT 'ftdm_bank_core_tgt.account_transactions', count(*)
  FROM ftdm_bank_core_tgt.account_transactions
UNION ALL
SELECT 'ftdm_bank_core_tgt.loans', count(*)
  FROM ftdm_bank_core_tgt.loans
UNION ALL
SELECT 'ftdm_bank_core_tgt.loan_payments', count(*)
  FROM ftdm_bank_core_tgt.loan_payments
ORDER BY table_name;
