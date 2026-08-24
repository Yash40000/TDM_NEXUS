-- Empty Oracle XE 11g target for the ForgeTDM cross-engine banking demo.
-- Owned scope: user/schema FTDM_BANK_CARDS_TGT only.
-- This script never drops, truncates, or deletes an object or row.

whenever sqlerror exit sql.sqlcode rollback
set define on
set verify off
set echo off
set serveroutput on

accept FTDM_BANK_CARDS_TGT_PASSWORD char prompt 'FTDM_BANK_CARDS_TGT password (new if absent; current if existing): ' hide
accept FTDM_ORACLE_CONNECT char default '//localhost:1521/XE' prompt 'Oracle connect identifier [//localhost:1521/XE]: '

declare
    l_user_count   number;
    l_table_count  number;
    l_marker_count number;
    l_password     varchar2(4000) := q'~&FTDM_BANK_CARDS_TGT_PASSWORD~';
begin
    select count(*)
      into l_user_count
      from all_users
     where username = 'FTDM_BANK_CARDS_TGT';

    if l_user_count = 0 then
        execute immediate
            'create user FTDM_BANK_CARDS_TGT identified by "' ||
            replace(l_password, '"', '""') ||
            '" default tablespace USERS temporary tablespace TEMP quota 100M on USERS';
        dbms_output.put_line('Created isolated target schema FTDM_BANK_CARDS_TGT.');
    else
        select count(*)
          into l_table_count
          from all_tables
         where owner = 'FTDM_BANK_CARDS_TGT';

        select count(*)
          into l_marker_count
          from all_tables
         where owner = 'FTDM_BANK_CARDS_TGT'
           and table_name = 'FTDM_DEMO_METADATA';

        if l_table_count > 0 and l_marker_count = 0 then
            raise_application_error(
                -20001,
                'Collision guard: FTDM_BANK_CARDS_TGT owns tables but is not marked as this ForgeTDM target demo.'
            );
        end if;

        dbms_output.put_line('Schema FTDM_BANK_CARDS_TGT already exists and passed the collision guard.');
    end if;
end;
/

grant create session, create table to FTDM_BANK_CARDS_TGT;
alter user FTDM_BANK_CARDS_TGT quota 100M on USERS;

prompt Connecting as FTDM_BANK_CARDS_TGT with the password supplied above.
connect FTDM_BANK_CARDS_TGT/"&FTDM_BANK_CARDS_TGT_PASSWORD"@&FTDM_ORACLE_CONNECT
undefine FTDM_BANK_CARDS_TGT_PASSWORD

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
            values ('FORGETDM_ENTITY_ARCH_BANKING_TARGET_V1', 1, timestamp '2026-08-22 00:00:00')
        ~';
        commit;
    else
        execute immediate q'~
            select count(*)
              from FTDM_DEMO_METADATA
             where DEMO_ID = 'FORGETDM_ENTITY_ARCH_BANKING_TARGET_V1'
               and DEMO_VERSION = 1
        ~' into l_marker_row;

        if l_marker_row <> 1 then
            raise_application_error(
                -20002,
                'Collision guard: FTDM_DEMO_METADATA does not identify the expected ForgeTDM target demo.'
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
            dbms_output.put_line('Created empty table ' || upper(p_table_name) || '.');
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
            FRAUD_CASE_ID       number(12) primary key,
            CARD_CUSTOMER_ID    number(12) not null,
            PAYMENT_CARD_ID     number(12) not null,
            CARD_TRANSACTION_ID number(14),
            OPENED_AT           timestamp(6) not null,
            CASE_REASON         varchar2(40 char) not null,
            RISK_SCORE          number(5,2) not null,
            CASE_STATUS         varchar2(20 char) not null,
            INVESTIGATOR        varchar2(80 char) not null,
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
    'Target representation of the stable PostgreSQL customer business key';
comment on column CARD_ACCOUNTS.CORE_ACCOUNT_NO is
    'Target representation of the stable PostgreSQL account business key';
comment on column CARD_TRANSACTIONS.CORE_ACCOUNT_NO is
    'Target representation of the logical cross-database account relationship';
comment on column CARD_PAYMENTS.SOURCE_ACCOUNT_NO is
    'Target representation of the logical cross-database payment source account';

commit;

-- A new target reports zero for all seven business tables. A rerun preserves
-- any rows that ForgeTDM has already provisioned and reports current counts.
select 'FTDM_BANK_CARDS_TGT.CARD_CUSTOMERS' table_name, count(*) row_count
  from CARD_CUSTOMERS
union all
select 'FTDM_BANK_CARDS_TGT.CARD_ACCOUNTS', count(*) from CARD_ACCOUNTS
union all
select 'FTDM_BANK_CARDS_TGT.PAYMENT_CARDS', count(*) from PAYMENT_CARDS
union all
select 'FTDM_BANK_CARDS_TGT.CARD_TRANSACTIONS', count(*) from CARD_TRANSACTIONS
union all
select 'FTDM_BANK_CARDS_TGT.CARD_PAYMENTS', count(*) from CARD_PAYMENTS
union all
select 'FTDM_BANK_CARDS_TGT.FRAUD_CASES', count(*) from FRAUD_CASES
union all
select 'FTDM_BANK_CARDS_TGT.CUSTOMER_PREFERENCES', count(*) from CUSTOMER_PREFERENCES
order by 1;

exit success
