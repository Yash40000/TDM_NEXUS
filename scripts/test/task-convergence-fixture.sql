-- Fictional acceptance data only. Install in a separate scenara_task_demo database.
CREATE SCHEMA task_source;
CREATE SCHEMA task_target;
CREATE TABLE task_source.customers(customer_id BIGINT PRIMARY KEY, region VARCHAR(8), tier VARCHAR(20));
CREATE TABLE task_source.accounts(account_id BIGINT PRIMARY KEY, customer_id BIGINT NOT NULL REFERENCES task_source.customers, status VARCHAR(20), balance NUMERIC(24,4));
INSERT INTO task_source.customers VALUES(1,'NY','STANDARD'),(2,'CA','STANDARD');
INSERT INTO task_source.accounts VALUES(10,1,'ACTIVE',1234567890123456.7890),(11,1,'ACTIVE',23.45),(12,2,'ACTIVE',12.34);
CREATE TABLE task_target.customers(LIKE task_source.customers INCLUDING ALL);
CREATE TABLE task_target.accounts(LIKE task_source.accounts INCLUDING ALL);
ALTER TABLE task_target.accounts ADD FOREIGN KEY(customer_id) REFERENCES task_target.customers;
CREATE TABLE task_target.pipeline_evidence(id BIGINT PRIMARY KEY, label VARCHAR(40));
