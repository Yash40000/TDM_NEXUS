-- All names, identifiers and values below are fictional. They are source fixtures, never client data.
INSERT INTO pc.pc_customer VALUES ('C-GA-1001','PARTY-GA-1001','Avery Morgan',DATE '1988-04-12','900-12-1001','14 Fictional Oak Lane, Atlanta GA');
INSERT INTO pc.pc_customer VALUES ('C-GA-2001','PARTY-GA-2001','Jordan Ellis',DATE '1991-06-18','900-12-2001','28 Sample Pine Way, Macon GA');
INSERT INTO pc.pc_customer VALUES ('C-AZ-3001','PARTY-AZ-3001','Taylor Rowan',DATE '1984-10-05','900-12-3001','35 Example Mesa Road, Phoenix AZ');

INSERT INTO pc.pc_policy(policy_number,customer_id,scenario_code,state_code,status,transaction_type,effective_date,expiration_date) VALUES ('P-GA-1001','C-GA-1001','DUI_RENEWAL','GA','ACTIVE','RENEWAL',DATE '2026-07-20',DATE '2027-07-20');
INSERT INTO pc.pc_policy(policy_number,customer_id,scenario_code,state_code,status,transaction_type,effective_date,expiration_date) VALUES ('P-GA-2001','C-GA-2001','BILLING_DELINQUENCY','GA','ACTIVE','POLICY_CHANGE',DATE '2026-01-15',DATE '2027-01-15');
INSERT INTO pc.pc_policy(policy_number,customer_id,scenario_code,state_code,status,transaction_type,effective_date,expiration_date) VALUES ('P-AZ-3001','C-AZ-3001','CLAIM_PARTIAL_CHECK','AZ','ACTIVE','NEW_BUSINESS',DATE '2026-03-01',DATE '2027-03-01');

INSERT INTO pc.pc_driver VALUES ('D-GA-1001','P-GA-1001','Avery Morgan','GA-DEMO-1001',2,DATE '2025-09-25');
INSERT INTO pc.pc_driver VALUES ('D-GA-2001','P-GA-2001','Jordan Ellis','GA-DEMO-2001',0,NULL);
INSERT INTO pc.pc_driver VALUES ('D-AZ-3001','P-AZ-3001','Taylor Rowan','AZ-DEMO-3001',0,NULL);
INSERT INTO pc.pc_vehicle VALUES ('V-GA-1001','P-GA-1001','1HGBH41JXMN109001','Fictional sedan');
INSERT INTO pc.pc_vehicle VALUES ('V-GA-2001','P-GA-2001','1HGBH41JXMN109002','Fictional SUV');
INSERT INTO pc.pc_vehicle VALUES ('V-AZ-3001','P-AZ-3001','1HGBH41JXMN109003','Fictional hatchback');
INSERT INTO pc.pc_coverage(coverage_id,policy_number,coverage_code,limit_description) VALUES ('CV-GA-1001-BI','P-GA-1001','BI','100000/300000');
INSERT INTO pc.pc_coverage(coverage_id,policy_number,coverage_code,limit_description) VALUES ('CV-GA-1001-PD','P-GA-1001','PD','100000');
INSERT INTO pc.pc_coverage(coverage_id,policy_number,coverage_code,limit_description) VALUES ('CV-GA-2001-BI','P-GA-2001','BI','50000/100000');
INSERT INTO pc.pc_coverage(coverage_id,policy_number,coverage_code,limit_description) VALUES ('CV-AZ-3001-COLL','P-AZ-3001','COLLISION','ACTUAL_CASH_VALUE');

INSERT INTO bc.bc_account VALUES ('BA-GA-1001','P-GA-1001','PARTY-GA-1001','Avery Morgan','CURRENT');
INSERT INTO bc.bc_account VALUES ('BA-GA-2001','P-GA-2001','PARTY-GA-2001','Jordan Ellis','DELINQUENT');
INSERT INTO bc.bc_account VALUES ('BA-AZ-3001','P-AZ-3001','PARTY-AZ-3001','Taylor Rowan','CURRENT');
INSERT INTO bc.bc_invoice VALUES ('I-GA-1001','BA-GA-1001',DATE '2026-11-30',125.00,'OPEN');
INSERT INTO bc.bc_invoice VALUES ('I-GA-2001','BA-GA-2001',DATE '2026-10-01',210.00,'OVERDUE');
INSERT INTO bc.bc_invoice VALUES ('I-AZ-3001','BA-AZ-3001',DATE '2026-11-25',145.00,'OPEN');
INSERT INTO bc.bc_payment VALUES ('PAY-GA-2001','I-GA-2001',210.00,'FAILED');

INSERT INTO cc.cc_claim VALUES ('CL-AZ-3001','P-AZ-3001','PARTY-AZ-3001','Taylor Rowan','OPEN',DATE '2026-10-10');
INSERT INTO cc.cc_exposure(exposure_id,claim_number,vehicle_id,reserve_amount,status) VALUES ('EX-AZ-3001','CL-AZ-3001','V-AZ-3001',5000.00,'OPEN');
INSERT INTO cc.cc_check(check_id,exposure_id,amount,status) VALUES ('CHK-AZ-3001','EX-AZ-3001',1000.00,'ISSUED');

INSERT INTO guidewire_demo_installation VALUES (1,CURRENT_TIMESTAMP);
