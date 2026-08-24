# Cross-engine banking Entity Architecture demo

This folder defines an isolated, deterministic two-application banking model for
ForgeTDM Entity Architecture. It is intentionally small enough to inspect on the
canvas while still exercising cross-database relationships, PII discovery,
subset traversal, masking, synthetic generation, provisioning, reconciliation,
and certification.

All four source and target scripts were executed against the verified local
PostgreSQL and Oracle XE instances on 2026-08-22. Source row counts and empty
target row counts passed; source reruns also passed their collision guards.

## Safety and ownership boundary

- PostgreSQL owns only the schema `ftdm_bank_core` in database `sourcedb`.
- Oracle owns only the user/schema `FTDM_BANK_CARDS`.
- The verified empty PostgreSQL target owns only `ftdm_bank_core_tgt` in
  `targetdb`.
- The verified empty Oracle target owns only `FTDM_BANK_CARDS_TGT` on XE.
- None of the scripts contains `DROP`, `TRUNCATE`, `DELETE`, or a real password.
- The scripts preserve existing objects. Source scripts reconcile only fixed
  sample rows by primary key; target scripts never seed business rows.
- If a same-named existing table has an incompatible shape, the load fails
  visibly instead of modifying or replacing that table.
- The Oracle script never changes the password of an existing user.

## Verified local connections

| Application | Engine | JDBC URL | Database/service | Schema | User |
|---|---|---|---|---|---|
| Core Banking | PostgreSQL 17.10 | `jdbc:postgresql://localhost:5433/sourcedb` | `sourcedb` | `ftdm_bank_core` | `postgres` |
| Card Servicing | Oracle XE 11.2.0.2 | `jdbc:oracle:thin:@localhost:1521:XE` | `XE` | `FTDM_BANK_CARDS` | `FTDM_BANK_CARDS` |

Verified empty target connections:

| Target member | Engine | JDBC URL | Database/service | Schema | User |
|---|---|---|---|---|---|
| Core Banking target | PostgreSQL 17 | `jdbc:postgresql://localhost:5433/targetdb` | `targetdb` | `ftdm_bank_core_tgt` | `postgres` |
| Card Servicing target | Oracle XE 11.2.0.2 | `jdbc:oracle:thin:@localhost:1521:XE` | `XE` | `FTDM_BANK_CARDS_TGT` | `FTDM_BANK_CARDS_TGT` |

Do not put passwords in this repository. Enter them interactively or use the
approved secret mechanism for the local environment. The current local lab
passwords are supplied in the execution handoff, not stored in these files.

## Verified local state

- PostgreSQL `ftdm_bank_core`: 5 business tables; 3 customers, 4 accounts,
  4 account transactions, 2 loans, and 3 loan payments.
- Oracle `FTDM_BANK_CARDS`: 7 business tables; 3 card customers, 3 card
  accounts, 3 payment cards, 3 card transactions, 3 card payments, 2 fraud
  cases, and 3 customer preferences.
- Oracle also contains `FTDM_DEMO_METADATA`, a one-row collision marker. Omit
  this technical table when composing the Entity Architecture.
- PostgreSQL `targetdb.ftdm_bank_core_tgt`: 5 matching business tables, all at
  zero rows after creation.
- Oracle `FTDM_BANK_CARDS_TGT`: 7 matching business tables, all at zero rows
  after creation.
- Each target includes its own one-row `FTDM_DEMO_METADATA` collision marker;
  omit it from table mappings.
- Existing `be_core` and `BE_CARDS` fixtures were not changed.

## Build the physical fixtures

### PostgreSQL

Run as a role that can connect to `sourcedb` and create a schema:

```powershell
& 'C:\Program Files\PostgreSQL\17\bin\psql.exe' -X -h localhost -p 5433 -U postgres -d sourcedb -W -v ON_ERROR_STOP=1 -f '.\demo\entity-architecture-banking\postgres-core-banking.sql'
```

The script enables `ON_ERROR_STOP`, runs DDL and seed reconciliation in one
transaction, and prints row counts at the end.

### Oracle XE

Run the script through the verified local XE administrative connection:

```powershell
& 'C:\oraclexe\app\oracle\product\11.2.0\server\bin\sqlplus.exe' '/ as sysdba' '@.\demo\entity-architecture-banking\oracle-xe-card-banking.sql'
```

The script prompts once, without echoing, for the `FTDM_BANK_CARDS` password:
use a new value when the schema is absent or its current value when it already
exists. The default connect identifier is `//localhost:1521/XE`. A marker-table
collision guard refuses to use a same-named schema that already owns unrelated
tables. The technical `FTDM_DEMO_METADATA` marker is not part of the business
entity.

## Recreate or verify empty target fixtures

The target scripts reproduce the source table names, column types, checks, and
foreign keys, but insert no business rows. Both include a technical collision
marker and refuse to adopt a same-named schema that already owns unrelated
tables. They do not clear a target that ForgeTDM has subsequently populated.

PostgreSQL target:

```powershell
& 'C:\Program Files\PostgreSQL\17\bin\psql.exe' -X -h localhost -p 5433 -U postgres -d targetdb -W -v ON_ERROR_STOP=1 -f '.\demo\entity-architecture-banking\postgres-core-banking-target.sql'
```

Oracle XE target:

```powershell
& 'C:\oraclexe\app\oracle\product\11.2.0\server\bin\sqlplus.exe' '/ as sysdba' '@.\demo\entity-architecture-banking\oracle-xe-card-banking-target.sql'
```

The Oracle target script prompts once, without echoing, for the new or current
`FTDM_BANK_CARDS_TGT` password and defaults to `//localhost:1521/XE`. Omit
`FTDM_DEMO_METADATA` from the ForgeTDM table selection in both targets.

## Physical tables and deterministic fixture rows

| Application | Table | Rows supplied | Role |
|---|---|---:|---|
| Core Banking | `customers` | 3 | Customer root and stable business identity |
| Core Banking | `accounts` | 4 | Deposit accounts owned by customers |
| Core Banking | `account_transactions` | 4 | Account ledger activity |
| Core Banking | `loans` | 2 | Loans tied to customer and disbursement account |
| Core Banking | `loan_payments` | 3 | Loan payments tied to loan and funding account |
| Card Servicing | `CARD_CUSTOMERS` | 3 | Card-system customer projection |
| Card Servicing | `CARD_ACCOUNTS` | 3 | Card accounts mapped to core accounts |
| Card Servicing | `PAYMENT_CARDS` | 3 | Payment cards, including protected card number |
| Card Servicing | `CARD_TRANSACTIONS` | 3 | Card purchase/authorization activity |
| Card Servicing | `CARD_PAYMENTS` | 3 | Card repayments from core accounts |
| Card Servicing | `FRAUD_CASES` | 2 | Customer/card/transaction fraud review |
| Card Servicing | `CUSTOMER_PREFERENCES` | 3 | Alert, delivery, language, and consent settings |

All names, identifiers, phone numbers, addresses, tax identifiers, and card
numbers are deterministic fictional test values under reserved example data
conventions. They are still intentionally shaped like PII so discovery and
masking can be demonstrated.

## Exact relationship map

Catalog-defined PostgreSQL foreign keys:

1. `ftdm_bank_core.accounts.customer_id -> customers.customer_id`
2. `ftdm_bank_core.account_transactions.account_id -> accounts.account_id`
3. `ftdm_bank_core.loans.customer_id -> customers.customer_id`
4. `ftdm_bank_core.loans.disbursement_account_id -> accounts.account_id`
5. `ftdm_bank_core.loan_payments.loan_id -> loans.loan_id`
6. `ftdm_bank_core.loan_payments.from_account_id -> accounts.account_id`

Catalog-defined Oracle foreign keys:

1. `FTDM_BANK_CARDS.CARD_ACCOUNTS.CARD_CUSTOMER_ID -> CARD_CUSTOMERS.CARD_CUSTOMER_ID`
2. `FTDM_BANK_CARDS.PAYMENT_CARDS.CARD_ACCOUNT_ID -> CARD_ACCOUNTS.CARD_ACCOUNT_ID`
3. `FTDM_BANK_CARDS.CARD_TRANSACTIONS.PAYMENT_CARD_ID -> PAYMENT_CARDS.PAYMENT_CARD_ID`
4. `FTDM_BANK_CARDS.CARD_PAYMENTS.CARD_ACCOUNT_ID -> CARD_ACCOUNTS.CARD_ACCOUNT_ID`
5. `FTDM_BANK_CARDS.FRAUD_CASES.CARD_CUSTOMER_ID -> CARD_CUSTOMERS.CARD_CUSTOMER_ID`
6. `FTDM_BANK_CARDS.FRAUD_CASES.PAYMENT_CARD_ID -> PAYMENT_CARDS.PAYMENT_CARD_ID`
7. `FTDM_BANK_CARDS.FRAUD_CASES.CARD_TRANSACTION_ID -> CARD_TRANSACTIONS.CARD_TRANSACTION_ID`
8. `FTDM_BANK_CARDS.CUSTOMER_PREFERENCES.CARD_CUSTOMER_ID -> CARD_CUSTOMERS.CARD_CUSTOMER_ID`

Tool-defined cross-database relationships to author in ForgeTDM:

1. `ftdm_bank_core.customers.customer_no <-> FTDM_BANK_CARDS.CARD_CUSTOMERS.CORE_CUSTOMER_NO`
   - relation kind: `SAME_AS`
   - stable domain: `bank-customer-number`
2. `ftdm_bank_core.accounts.account_no <-> FTDM_BANK_CARDS.CARD_ACCOUNTS.CORE_ACCOUNT_NO`
   - relation kind: `SAME_AS`
   - stable domain: `bank-account-number`
3. `ftdm_bank_core.accounts.account_no -> FTDM_BANK_CARDS.CARD_TRANSACTIONS.CORE_ACCOUNT_NO`
   - relation kind: `PARENT_CHILD`
   - stable domain: `bank-account-number`
4. `ftdm_bank_core.accounts.account_no -> FTDM_BANK_CARDS.CARD_PAYMENTS.SOURCE_ACCOUNT_NO`
   - relation kind: `PARENT_CHILD`
   - stable domain: `bank-account-number`

These cross-database links are deliberately not physical database foreign keys.
ForgeTDM should persist them as tool-defined relationships and keep them
visually distinguishable from catalog-defined keys.

## Intended Entity Architecture configuration

- Entity application name: **Retail Banking Customer 360**
- Root/driver: `Core Banking / sourcedb / ftdm_bank_core / customers`
- Example driver criterion:
  `customer_no IN ('CUST-000001', 'CUST-000002')`
- Enable Q2 from each parent toward dependent children so selected customers
  include their accounts, transactions, loans, loan payments, card accounts,
  payment cards, card transactions, card payments, fraud cases, and preferences.
- Enable Q1 in the reverse direction so a selected child always brings its
  required parent and cannot become orphaned.
- Use database/catalog relationships for same-engine foreign keys and
  tool-defined relationships for the four cross-database links above.
- Keep `customers.customer_no` and `CARD_CUSTOMERS.CORE_CUSTOMER_NO` in one
  deterministic identity domain.
- Keep all four account-number representations in one deterministic
  `bank-account-number` domain.

Suggested PII review:

| Field family | Example columns | Suggested treatment |
|---|---|---|
| Customer identity | first name, last name, date of birth, tax identifier | Approve PII; consistent deterministic masking by customer identity |
| Contact | email address, mobile phone | Approve PII; format-preserving email/phone rules |
| Account identity | account number, core account number, source account number | Approve sensitive identifier; one cross-application deterministic domain |
| Payment card | card number | Approve PCI/PII; tokenization or compatible format-preserving mask |
| Operational values | balances, amounts, interest, risk score | Classify as confidential financial data; preserve numeric constraints |

## What to verify in ForgeTDM

1. Add **Core Banking** with PostgreSQL database `sourcedb`, schema
   `ftdm_bank_core`, and all five tables.
2. Add **Card Servicing** with the Oracle connection, schema
   `FTDM_BANK_CARDS`, and all seven tables.
3. Confirm every node appears immediately and the two application groups remain
   separate.
4. Draw the four cross-database links exactly as listed and save/reload.
5. Expand nodes and confirm type, length/precision, PK/FK, and PII are distinct.
6. Select the root, enable Q1/Q2, and use **Show steps** to confirm the traversal
   order.
7. Approve/reject discovered PII and assign masking, synthetic, or passthrough
   behavior per field.
8. Publish the entity, create one independently routed target per application,
   review the logical and per-application physical plan, then run only against
   dedicated target schemas.
9. Reconcile row counts, business keys, internal RI, cross-database account and
   customer links, privacy outcomes, and application-specific load results
   before certification.

The intended design is shown in
[`banking-entity-architecture.svg`](./banking-entity-architecture.svg).
