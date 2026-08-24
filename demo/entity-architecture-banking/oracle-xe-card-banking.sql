-- ForgeTDM cross-engine Entity Architecture demo: Oracle XE card servicing.
-- Owned scope: user/schema FTDM_BANK_CARDS only.
-- Run this while connected as an Oracle administrator in the intended XE
-- database/PDB. The script never drops a user or object and never changes an
-- existing user's password. Re-running it reconciles only the fixed demo rows.

whenever sqlerror exit sql.sqlcode rollback
set define on
set verify off
set echo off
set serveroutput on

accept FTDM_BANK_CARDS_PASSWORD char prompt 'FTDM_BANK_CARDS password (new if absent; current if existing): ' hide
accept FTDM_ORACLE_CONNECT char default '//localhost:1521/XE' prompt 'Oracle connect identifier [//localhost:1521/XE]: '

declare
    l_user_count   number;
    l_table_count  number;
    l_marker_count number;
    l_password     varchar2(4000) := q'~&FTDM_BANK_CARDS_PASSWORD~';
begin
    select count(*)
      into l_user_count
      from all_users
     where username = 'FTDM_BANK_CARDS';

    if l_user_count = 0 then
        execute immediate
            'create user FTDM_BANK_CARDS identified by "' ||
            replace(l_password, '"', '""') ||
            '" default tablespace USERS temporary tablespace TEMP quota 100M on USERS';
        dbms_output.put_line('Created isolated schema FTDM_BANK_CARDS.');
    else
        select count(*)
          into l_table_count
          from all_tables
         where owner = 'FTDM_BANK_CARDS';

        select count(*)
          into l_marker_count
          from all_tables
         where owner = 'FTDM_BANK_CARDS'
           and table_name = 'FTDM_DEMO_METADATA';

        if l_table_count > 0 and l_marker_count = 0 then
            raise_application_error(
                -20001,
                'Collision guard: FTDM_BANK_CARDS already owns tables but is not marked as this ForgeTDM demo.'
            );
        end if;

        dbms_output.put_line('Schema FTDM_BANK_CARDS already exists and passed the collision guard.');
    end if;
end;
/

grant create session, create table to FTDM_BANK_CARDS;
alter user FTDM_BANK_CARDS quota 100M on USERS;

prompt Connecting as FTDM_BANK_CARDS with the password supplied above.
connect FTDM_BANK_CARDS/"&FTDM_BANK_CARDS_PASSWORD"@&FTDM_ORACLE_CONNECT
undefine FTDM_BANK_CARDS_PASSWORD

declare
    l_marker_table number;
    l_marker_row   number;
begin
    select count(*)
      into l_marker_table
      from user_tables
     where table_name = 'FTDM_DEMO_METADATA';

    if l_marker_table = 0 then
        execute immediate q'~
            create table FTDM_DEMO_METADATA (
                DEMO_ID       varchar2(80 char) primary key,
                DEMO_VERSION  number(4) not null,
                CREATED_AT    timestamp(6) not null
            )~';

        execute immediate q'~
            insert into FTDM_DEMO_METADATA (DEMO_ID, DEMO_VERSION, CREATED_AT)
            values ('FORGETDM_ENTITY_ARCH_BANKING_V1', 1, timestamp '2026-08-22 00:00:00')
        ~';
        commit;
    else
        execute immediate q'~
            select count(*)
              from FTDM_DEMO_METADATA
             where DEMO_ID = 'FORGETDM_ENTITY_ARCH_BANKING_V1'
               and DEMO_VERSION = 1
        ~' into l_marker_row;

        if l_marker_row <> 1 then
            raise_application_error(
                -20002,
                'Collision guard: FTDM_DEMO_METADATA does not identify the expected ForgeTDM banking demo.'
            );
        end if;
    end if;
end;
/

declare
    procedure create_table_if_missing(
        p_table_name in varchar2,
        p_ddl        in varchar2
    ) is
        l_count number;
    begin
        select count(*)
          into l_count
          from user_tables
         where table_name = upper(p_table_name);

        if l_count = 0 then
            execute immediate p_ddl;
            dbms_output.put_line('Created table ' || upper(p_table_name) || '.');
        else
            dbms_output.put_line('Table ' || upper(p_table_name) || ' already exists; preserved.');
        end if;
    end;

    procedure create_index_if_missing(
        p_index_name in varchar2,
        p_ddl        in varchar2
    ) is
        l_count number;
    begin
        select count(*)
          into l_count
          from user_indexes
         where index_name = upper(p_index_name);

        if l_count = 0 then
            execute immediate p_ddl;
        end if;
    end;
begin
    create_table_if_missing('CARD_CUSTOMERS', q'~
        create table CARD_CUSTOMERS (
            CARD_CUSTOMER_ID  number(12) primary key,
            CORE_CUSTOMER_NO  varchar2(20 char) not null unique,
            PARTY_REF         varchar2(24 char) not null unique,
            FIRST_NAME        varchar2(60 char) not null,
            LAST_NAME         varchar2(60 char) not null,
            DATE_OF_BIRTH     date not null,
            EMAIL_ADDRESS     varchar2(160 char) not null,
            MOBILE_PHONE      varchar2(24 char) not null,
            SERVICING_STATUS  varchar2(20 char) not null,
            CREATED_AT        timestamp(6) not null,
            UPDATED_AT        timestamp(6) not null,
            constraint CK_CARD_CUST_STATUS
                check (SERVICING_STATUS in ('ACTIVE', 'RESTRICTED', 'CLOSED'))
        )~');

    create_table_if_missing('CARD_ACCOUNTS', q'~
        create table CARD_ACCOUNTS (
            CARD_ACCOUNT_ID   number(12) primary key,
            CARD_CUSTOMER_ID  number(12) not null,
            CORE_ACCOUNT_NO   varchar2(24 char) not null unique,
            ACCOUNT_STATUS    varchar2(20 char) not null,
            CREDIT_LIMIT      number(14,2) not null,
            CURRENT_BALANCE   number(14,2) not null,
            CURRENCY_CODE     char(3 char) not null,
            OPENED_ON         date not null,
            BILLING_CYCLE_DAY number(2) not null,
            constraint FK_CARD_ACCT_CUSTOMER
                foreign key (CARD_CUSTOMER_ID)
                references CARD_CUSTOMERS(CARD_CUSTOMER_ID),
            constraint CK_CARD_ACCT_STATUS
                check (ACCOUNT_STATUS in ('OPEN', 'SUSPENDED', 'CLOSED')),
            constraint CK_CARD_BILL_DAY
                check (BILLING_CYCLE_DAY between 1 and 28)
        )~');

    create_table_if_missing('PAYMENT_CARDS', q'~
        create table PAYMENT_CARDS (
            PAYMENT_CARD_ID   number(12) primary key,
            CARD_ACCOUNT_ID   number(12) not null,
            CARD_TOKEN_REF    varchar2(40 char) not null unique,
            CARD_NUMBER       varchar2(19 char) not null unique,
            CARD_TYPE         varchar2(20 char) not null,
            EXPIRY_MONTH      number(2) not null,
            EXPIRY_YEAR       number(4) not null,
            CARD_STATUS       varchar2(20 char) not null,
            constraint FK_PAYMENT_CARD_ACCOUNT
                foreign key (CARD_ACCOUNT_ID)
                references CARD_ACCOUNTS(CARD_ACCOUNT_ID),
            constraint CK_PAYMENT_CARD_TYPE
                check (CARD_TYPE in ('VISA', 'MASTERCARD', 'DEBIT')),
            constraint CK_PAYMENT_CARD_STATUS
                check (CARD_STATUS in ('ACTIVE', 'BLOCKED', 'EXPIRED')),
            constraint CK_PAYMENT_CARD_MONTH
                check (EXPIRY_MONTH between 1 and 12)
        )~');

    create_table_if_missing('CARD_TRANSACTIONS', q'~
        create table CARD_TRANSACTIONS (
            CARD_TRANSACTION_ID number(14) primary key,
            PAYMENT_CARD_ID     number(12) not null,
            CORE_ACCOUNT_NO     varchar2(24 char) not null,
            TRANSACTION_REF     varchar2(32 char) not null unique,
            TRANSACTION_TS      timestamp(6) not null,
            MERCHANT_NAME       varchar2(120 char) not null,
            MERCHANT_CATEGORY   varchar2(8 char) not null,
            AMOUNT              number(14,2) not null,
            CURRENCY_CODE       char(3 char) not null,
            CHANNEL             varchar2(20 char) not null,
            TRANSACTION_STATUS  varchar2(20 char) not null,
            constraint FK_CARD_TX_PAYMENT_CARD
                foreign key (PAYMENT_CARD_ID)
                references PAYMENT_CARDS(PAYMENT_CARD_ID),
            constraint CK_CARD_TX_STATUS
                check (TRANSACTION_STATUS in ('AUTHORIZED', 'POSTED', 'DECLINED', 'REVERSED'))
        )~');

    create_table_if_missing('CARD_PAYMENTS', q'~
        create table CARD_PAYMENTS (
            CARD_PAYMENT_ID   number(14) primary key,
            CARD_ACCOUNT_ID   number(12) not null,
            SOURCE_ACCOUNT_NO varchar2(24 char) not null,
            PAYMENT_REF       varchar2(32 char) not null unique,
            PAYMENT_TS        timestamp(6) not null,
            AMOUNT            number(14,2) not null,
            PAYMENT_METHOD    varchar2(20 char) not null,
            PAYMENT_STATUS    varchar2(20 char) not null,
            constraint FK_CARD_PAYMENT_ACCOUNT
                foreign key (CARD_ACCOUNT_ID)
                references CARD_ACCOUNTS(CARD_ACCOUNT_ID),
            constraint CK_CARD_PAYMENT_STATUS
                check (PAYMENT_STATUS in ('SCHEDULED', 'POSTED', 'RETURNED'))
        )~');

    create_table_if_missing('FRAUD_CASES', q'~
        create table FRAUD_CASES (
            FRAUD_CASE_ID      number(12) primary key,
            CARD_CUSTOMER_ID   number(12) not null,
            PAYMENT_CARD_ID    number(12) not null,
            CARD_TRANSACTION_ID number(14),
            OPENED_AT          timestamp(6) not null,
            CASE_REASON        varchar2(40 char) not null,
            RISK_SCORE         number(5,2) not null,
            CASE_STATUS        varchar2(20 char) not null,
            INVESTIGATOR       varchar2(80 char) not null,
            constraint FK_FRAUD_CUSTOMER
                foreign key (CARD_CUSTOMER_ID)
                references CARD_CUSTOMERS(CARD_CUSTOMER_ID),
            constraint FK_FRAUD_PAYMENT_CARD
                foreign key (PAYMENT_CARD_ID)
                references PAYMENT_CARDS(PAYMENT_CARD_ID),
            constraint FK_FRAUD_CARD_TX
                foreign key (CARD_TRANSACTION_ID)
                references CARD_TRANSACTIONS(CARD_TRANSACTION_ID),
            constraint CK_FRAUD_SCORE
                check (RISK_SCORE between 0 and 100),
            constraint CK_FRAUD_STATUS
                check (CASE_STATUS in ('OPEN', 'REVIEW', 'CLOSED'))
        )~');

    create_table_if_missing('CUSTOMER_PREFERENCES', q'~
        create table CUSTOMER_PREFERENCES (
            CARD_CUSTOMER_ID   number(12) primary key,
            STATEMENT_DELIVERY varchar2(20 char) not null,
            SMS_ALERTS         char(1 char) not null,
            EMAIL_ALERTS       char(1 char) not null,
            PREFERRED_LANGUAGE varchar2(10 char) not null,
            MARKETING_CONSENT  char(1 char) not null,
            UPDATED_AT         timestamp(6) not null,
            constraint FK_CARD_PREF_CUSTOMER
                foreign key (CARD_CUSTOMER_ID)
                references CARD_CUSTOMERS(CARD_CUSTOMER_ID),
            constraint CK_CARD_PREF_FLAGS
                check (SMS_ALERTS in ('Y','N') and EMAIL_ALERTS in ('Y','N') and MARKETING_CONSENT in ('Y','N'))
        )~');

    create_index_if_missing(
        'IX_CARD_ACCOUNTS_CUSTOMER',
        'create index IX_CARD_ACCOUNTS_CUSTOMER on CARD_ACCOUNTS(CARD_CUSTOMER_ID)');
    create_index_if_missing(
        'IX_PAYMENT_CARDS_ACCOUNT',
        'create index IX_PAYMENT_CARDS_ACCOUNT on PAYMENT_CARDS(CARD_ACCOUNT_ID)');
    create_index_if_missing(
        'IX_CARD_TX_CARD_TIME',
        'create index IX_CARD_TX_CARD_TIME on CARD_TRANSACTIONS(PAYMENT_CARD_ID, TRANSACTION_TS)');
    create_index_if_missing(
        'IX_CARD_TX_CORE_ACCOUNT',
        'create index IX_CARD_TX_CORE_ACCOUNT on CARD_TRANSACTIONS(CORE_ACCOUNT_NO)');
    create_index_if_missing(
        'IX_CARD_PAYMENTS_ACCOUNT',
        'create index IX_CARD_PAYMENTS_ACCOUNT on CARD_PAYMENTS(CARD_ACCOUNT_ID, PAYMENT_TS)');
    create_index_if_missing(
        'IX_CARD_PAYMENTS_SOURCE',
        'create index IX_CARD_PAYMENTS_SOURCE on CARD_PAYMENTS(SOURCE_ACCOUNT_NO)');
    create_index_if_missing(
        'IX_FRAUD_CUSTOMER',
        'create index IX_FRAUD_CUSTOMER on FRAUD_CASES(CARD_CUSTOMER_ID)');
end;
/

comment on column CARD_CUSTOMERS.CORE_CUSTOMER_NO is
    'Stable business key matching PostgreSQL FTDM_BANK_CORE.CUSTOMERS.CUSTOMER_NO';
comment on column CARD_ACCOUNTS.CORE_ACCOUNT_NO is
    'Stable business key matching PostgreSQL FTDM_BANK_CORE.ACCOUNTS.ACCOUNT_NO';
comment on column CARD_TRANSACTIONS.CORE_ACCOUNT_NO is
    'Logical cross-database relationship to PostgreSQL account number';
comment on column CARD_PAYMENTS.SOURCE_ACCOUNT_NO is
    'Logical cross-database relationship to PostgreSQL payment source account';

merge into CARD_CUSTOMERS t
using (
    select 6001 CARD_CUSTOMER_ID, 'CUST-000001' CORE_CUSTOMER_NO, 'CARD-PARTY-000001' PARTY_REF,
           'Aisha' FIRST_NAME, 'Khan' LAST_NAME, date '1988-02-14' DATE_OF_BIRTH,
           'aisha.khan@example.test' EMAIL_ADDRESS, '+1-212-555-0101' MOBILE_PHONE,
           'ACTIVE' SERVICING_STATUS, timestamp '2024-01-15 09:00:00' CREATED_AT,
           timestamp '2026-07-01 15:30:00' UPDATED_AT from dual
    union all
    select 6002, 'CUST-000002', 'CARD-PARTY-000002', 'Marcus', 'Chen', date '1979-09-03',
           'marcus.chen@example.test', '+1-415-555-0102', 'ACTIVE',
           timestamp '2024-02-20 10:00:00', timestamp '2026-07-02 14:15:00' from dual
    union all
    select 6003, 'CUST-000003', 'CARD-PARTY-000003', 'Sofia', 'Ramirez', date '1992-11-28',
           'sofia.ramirez@example.test', '+1-305-555-0103', 'RESTRICTED',
           timestamp '2024-03-25 11:00:00', timestamp '2026-07-03 16:45:00' from dual
) s
on (t.CARD_CUSTOMER_ID = s.CARD_CUSTOMER_ID)
when matched then update set
    t.CORE_CUSTOMER_NO = s.CORE_CUSTOMER_NO,
    t.PARTY_REF = s.PARTY_REF,
    t.FIRST_NAME = s.FIRST_NAME,
    t.LAST_NAME = s.LAST_NAME,
    t.DATE_OF_BIRTH = s.DATE_OF_BIRTH,
    t.EMAIL_ADDRESS = s.EMAIL_ADDRESS,
    t.MOBILE_PHONE = s.MOBILE_PHONE,
    t.SERVICING_STATUS = s.SERVICING_STATUS,
    t.CREATED_AT = s.CREATED_AT,
    t.UPDATED_AT = s.UPDATED_AT
when not matched then insert (
    CARD_CUSTOMER_ID, CORE_CUSTOMER_NO, PARTY_REF, FIRST_NAME, LAST_NAME,
    DATE_OF_BIRTH, EMAIL_ADDRESS, MOBILE_PHONE, SERVICING_STATUS, CREATED_AT, UPDATED_AT
) values (
    s.CARD_CUSTOMER_ID, s.CORE_CUSTOMER_NO, s.PARTY_REF, s.FIRST_NAME, s.LAST_NAME,
    s.DATE_OF_BIRTH, s.EMAIL_ADDRESS, s.MOBILE_PHONE, s.SERVICING_STATUS, s.CREATED_AT, s.UPDATED_AT
);

merge into CARD_ACCOUNTS t
using (
    select 7001 CARD_ACCOUNT_ID, 6001 CARD_CUSTOMER_ID, 'ACCT-CHK-000001' CORE_ACCOUNT_NO,
           'OPEN' ACCOUNT_STATUS, 15000 CREDIT_LIMIT, 1240.65 CURRENT_BALANCE,
           'USD' CURRENCY_CODE, date '2021-04-12' OPENED_ON, 12 BILLING_CYCLE_DAY from dual
    union all
    select 7002, 6002, 'ACCT-CHK-000003', 'OPEN', 10000, 2150.40,
           'USD', date '2020-06-03', 18 from dual
    union all
    select 7003, 6003, 'ACCT-SAV-000004', 'SUSPENDED', 7500, 980.10,
           'USD', date '2023-01-24', 24 from dual
) s
on (t.CARD_ACCOUNT_ID = s.CARD_ACCOUNT_ID)
when matched then update set
    t.CARD_CUSTOMER_ID = s.CARD_CUSTOMER_ID,
    t.CORE_ACCOUNT_NO = s.CORE_ACCOUNT_NO,
    t.ACCOUNT_STATUS = s.ACCOUNT_STATUS,
    t.CREDIT_LIMIT = s.CREDIT_LIMIT,
    t.CURRENT_BALANCE = s.CURRENT_BALANCE,
    t.CURRENCY_CODE = s.CURRENCY_CODE,
    t.OPENED_ON = s.OPENED_ON,
    t.BILLING_CYCLE_DAY = s.BILLING_CYCLE_DAY
when not matched then insert (
    CARD_ACCOUNT_ID, CARD_CUSTOMER_ID, CORE_ACCOUNT_NO, ACCOUNT_STATUS,
    CREDIT_LIMIT, CURRENT_BALANCE, CURRENCY_CODE, OPENED_ON, BILLING_CYCLE_DAY
) values (
    s.CARD_ACCOUNT_ID, s.CARD_CUSTOMER_ID, s.CORE_ACCOUNT_NO, s.ACCOUNT_STATUS,
    s.CREDIT_LIMIT, s.CURRENT_BALANCE, s.CURRENCY_CODE, s.OPENED_ON, s.BILLING_CYCLE_DAY
);

merge into PAYMENT_CARDS t
using (
    select 8001 PAYMENT_CARD_ID, 7001 CARD_ACCOUNT_ID, 'CARD-TOKEN-000001' CARD_TOKEN_REF,
           '4111111111111001' CARD_NUMBER, 'VISA' CARD_TYPE, 4 EXPIRY_MONTH, 2029 EXPIRY_YEAR,
           'ACTIVE' CARD_STATUS from dual
    union all
    select 8002, 7002, 'CARD-TOKEN-000002', '5555555555551002', 'MASTERCARD', 9, 2028, 'ACTIVE' from dual
    union all
    select 8003, 7003, 'CARD-TOKEN-000003', '4111111111111003', 'VISA', 11, 2027, 'BLOCKED' from dual
) s
on (t.PAYMENT_CARD_ID = s.PAYMENT_CARD_ID)
when matched then update set
    t.CARD_ACCOUNT_ID = s.CARD_ACCOUNT_ID,
    t.CARD_TOKEN_REF = s.CARD_TOKEN_REF,
    t.CARD_NUMBER = s.CARD_NUMBER,
    t.CARD_TYPE = s.CARD_TYPE,
    t.EXPIRY_MONTH = s.EXPIRY_MONTH,
    t.EXPIRY_YEAR = s.EXPIRY_YEAR,
    t.CARD_STATUS = s.CARD_STATUS
when not matched then insert (
    PAYMENT_CARD_ID, CARD_ACCOUNT_ID, CARD_TOKEN_REF, CARD_NUMBER,
    CARD_TYPE, EXPIRY_MONTH, EXPIRY_YEAR, CARD_STATUS
) values (
    s.PAYMENT_CARD_ID, s.CARD_ACCOUNT_ID, s.CARD_TOKEN_REF, s.CARD_NUMBER,
    s.CARD_TYPE, s.EXPIRY_MONTH, s.EXPIRY_YEAR, s.CARD_STATUS
);

merge into CARD_TRANSACTIONS t
using (
    select 9001 CARD_TRANSACTION_ID, 8001 PAYMENT_CARD_ID, 'ACCT-CHK-000001' CORE_ACCOUNT_NO,
           'CARD-TXN-000001' TRANSACTION_REF, timestamp '2026-07-15 13:12:00' TRANSACTION_TS,
           'Metro Market' MERCHANT_NAME, '5411' MERCHANT_CATEGORY, 84.27 AMOUNT,
           'USD' CURRENCY_CODE, 'CONTACTLESS' CHANNEL, 'POSTED' TRANSACTION_STATUS from dual
    union all
    select 9002, 8002, 'ACCT-CHK-000003', 'CARD-TXN-000002', timestamp '2026-07-16 18:43:00',
           'Northwind Fuel', '5541', 125.40, 'USD', 'CHIP', 'POSTED' from dual
    union all
    select 9003, 8003, 'ACCT-SAV-000004', 'CARD-TXN-000003', timestamp '2026-07-17 08:15:00',
           'Contoso Travel', '4722', 500.00, 'USD', 'ECOMMERCE', 'DECLINED' from dual
) s
on (t.CARD_TRANSACTION_ID = s.CARD_TRANSACTION_ID)
when matched then update set
    t.PAYMENT_CARD_ID = s.PAYMENT_CARD_ID,
    t.CORE_ACCOUNT_NO = s.CORE_ACCOUNT_NO,
    t.TRANSACTION_REF = s.TRANSACTION_REF,
    t.TRANSACTION_TS = s.TRANSACTION_TS,
    t.MERCHANT_NAME = s.MERCHANT_NAME,
    t.MERCHANT_CATEGORY = s.MERCHANT_CATEGORY,
    t.AMOUNT = s.AMOUNT,
    t.CURRENCY_CODE = s.CURRENCY_CODE,
    t.CHANNEL = s.CHANNEL,
    t.TRANSACTION_STATUS = s.TRANSACTION_STATUS
when not matched then insert (
    CARD_TRANSACTION_ID, PAYMENT_CARD_ID, CORE_ACCOUNT_NO, TRANSACTION_REF,
    TRANSACTION_TS, MERCHANT_NAME, MERCHANT_CATEGORY, AMOUNT, CURRENCY_CODE,
    CHANNEL, TRANSACTION_STATUS
) values (
    s.CARD_TRANSACTION_ID, s.PAYMENT_CARD_ID, s.CORE_ACCOUNT_NO, s.TRANSACTION_REF,
    s.TRANSACTION_TS, s.MERCHANT_NAME, s.MERCHANT_CATEGORY, s.AMOUNT, s.CURRENCY_CODE,
    s.CHANNEL, s.TRANSACTION_STATUS
);

merge into CARD_PAYMENTS t
using (
    select 10001 CARD_PAYMENT_ID, 7001 CARD_ACCOUNT_ID, 'ACCT-CHK-000001' SOURCE_ACCOUNT_NO,
           'CARD-PMT-000001' PAYMENT_REF, timestamp '2026-07-05 12:00:00' PAYMENT_TS,
           650.00 AMOUNT, 'ACH' PAYMENT_METHOD, 'POSTED' PAYMENT_STATUS from dual
    union all
    select 10002, 7002, 'ACCT-CHK-000003', 'CARD-PMT-000002', timestamp '2026-07-08 12:00:00',
           425.00, 'ACH', 'POSTED' from dual
    union all
    select 10003, 7003, 'ACCT-SAV-000004', 'CARD-PMT-000003', timestamp '2026-07-10 12:00:00',
           200.00, 'MOBILE', 'RETURNED' from dual
) s
on (t.CARD_PAYMENT_ID = s.CARD_PAYMENT_ID)
when matched then update set
    t.CARD_ACCOUNT_ID = s.CARD_ACCOUNT_ID,
    t.SOURCE_ACCOUNT_NO = s.SOURCE_ACCOUNT_NO,
    t.PAYMENT_REF = s.PAYMENT_REF,
    t.PAYMENT_TS = s.PAYMENT_TS,
    t.AMOUNT = s.AMOUNT,
    t.PAYMENT_METHOD = s.PAYMENT_METHOD,
    t.PAYMENT_STATUS = s.PAYMENT_STATUS
when not matched then insert (
    CARD_PAYMENT_ID, CARD_ACCOUNT_ID, SOURCE_ACCOUNT_NO, PAYMENT_REF,
    PAYMENT_TS, AMOUNT, PAYMENT_METHOD, PAYMENT_STATUS
) values (
    s.CARD_PAYMENT_ID, s.CARD_ACCOUNT_ID, s.SOURCE_ACCOUNT_NO, s.PAYMENT_REF,
    s.PAYMENT_TS, s.AMOUNT, s.PAYMENT_METHOD, s.PAYMENT_STATUS
);

merge into FRAUD_CASES t
using (
    select 11001 FRAUD_CASE_ID, 6001 CARD_CUSTOMER_ID, 8001 PAYMENT_CARD_ID,
           9001 CARD_TRANSACTION_ID, timestamp '2026-07-15 14:00:00' OPENED_AT,
           'UNUSUAL_LOCATION' CASE_REASON, 72.50 RISK_SCORE,
           'REVIEW' CASE_STATUS, 'analyst-01' INVESTIGATOR from dual
    union all
    select 11002, 6003, 8003, 9003, timestamp '2026-07-17 08:20:00',
           'DECLINE_VELOCITY', 91.25, 'OPEN', 'analyst-02' from dual
) s
on (t.FRAUD_CASE_ID = s.FRAUD_CASE_ID)
when matched then update set
    t.CARD_CUSTOMER_ID = s.CARD_CUSTOMER_ID,
    t.PAYMENT_CARD_ID = s.PAYMENT_CARD_ID,
    t.CARD_TRANSACTION_ID = s.CARD_TRANSACTION_ID,
    t.OPENED_AT = s.OPENED_AT,
    t.CASE_REASON = s.CASE_REASON,
    t.RISK_SCORE = s.RISK_SCORE,
    t.CASE_STATUS = s.CASE_STATUS,
    t.INVESTIGATOR = s.INVESTIGATOR
when not matched then insert (
    FRAUD_CASE_ID, CARD_CUSTOMER_ID, PAYMENT_CARD_ID, CARD_TRANSACTION_ID,
    OPENED_AT, CASE_REASON, RISK_SCORE, CASE_STATUS, INVESTIGATOR
) values (
    s.FRAUD_CASE_ID, s.CARD_CUSTOMER_ID, s.PAYMENT_CARD_ID, s.CARD_TRANSACTION_ID,
    s.OPENED_AT, s.CASE_REASON, s.RISK_SCORE, s.CASE_STATUS, s.INVESTIGATOR
);

merge into CUSTOMER_PREFERENCES t
using (
    select 6001 CARD_CUSTOMER_ID, 'ELECTRONIC' STATEMENT_DELIVERY, 'Y' SMS_ALERTS,
           'Y' EMAIL_ALERTS, 'EN' PREFERRED_LANGUAGE, 'N' MARKETING_CONSENT,
           timestamp '2026-07-01 15:30:00' UPDATED_AT from dual
    union all
    select 6002, 'ELECTRONIC', 'Y', 'Y', 'EN', 'Y', timestamp '2026-07-02 14:15:00' from dual
    union all
    select 6003, 'PAPER', 'N', 'Y', 'ES', 'N', timestamp '2026-07-03 16:45:00' from dual
) s
on (t.CARD_CUSTOMER_ID = s.CARD_CUSTOMER_ID)
when matched then update set
    t.STATEMENT_DELIVERY = s.STATEMENT_DELIVERY,
    t.SMS_ALERTS = s.SMS_ALERTS,
    t.EMAIL_ALERTS = s.EMAIL_ALERTS,
    t.PREFERRED_LANGUAGE = s.PREFERRED_LANGUAGE,
    t.MARKETING_CONSENT = s.MARKETING_CONSENT,
    t.UPDATED_AT = s.UPDATED_AT
when not matched then insert (
    CARD_CUSTOMER_ID, STATEMENT_DELIVERY, SMS_ALERTS, EMAIL_ALERTS,
    PREFERRED_LANGUAGE, MARKETING_CONSENT, UPDATED_AT
) values (
    s.CARD_CUSTOMER_ID, s.STATEMENT_DELIVERY, s.SMS_ALERTS, s.EMAIL_ALERTS,
    s.PREFERRED_LANGUAGE, s.MARKETING_CONSENT, s.UPDATED_AT
);

commit;

select 'FTDM_BANK_CARDS.CARD_CUSTOMERS' table_name, count(*) row_count from CARD_CUSTOMERS
union all
select 'FTDM_BANK_CARDS.CARD_ACCOUNTS', count(*) from CARD_ACCOUNTS
union all
select 'FTDM_BANK_CARDS.PAYMENT_CARDS', count(*) from PAYMENT_CARDS
union all
select 'FTDM_BANK_CARDS.CARD_TRANSACTIONS', count(*) from CARD_TRANSACTIONS
union all
select 'FTDM_BANK_CARDS.CARD_PAYMENTS', count(*) from CARD_PAYMENTS
union all
select 'FTDM_BANK_CARDS.FRAUD_CASES', count(*) from FRAUD_CASES
union all
select 'FTDM_BANK_CARDS.CUSTOMER_PREFERENCES', count(*) from CUSTOMER_PREFERENCES
order by 1;

exit success
