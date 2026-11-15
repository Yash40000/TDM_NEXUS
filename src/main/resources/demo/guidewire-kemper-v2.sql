-- Fictional KCC S3 data-state demonstration. No KCC or Guidewire API is called.
INSERT INTO pc.pc_customer(customer_id,party_key,full_name,date_of_birth,ssn,street_address)
VALUES ('C-IL-4001','PARTY-IL-4001','Morgan Reed',DATE '1987-08-14','900-12-4001','40 Fictional Lake Drive, Chicago IL');
INSERT INTO pc.pc_policy(policy_number,customer_id,scenario_code,state_code,status,transaction_type,
                         effective_date,expiration_date,insurer_name,program_name,offering_name)
VALUES ('P-IL-4001','C-IL-4001','KEMPER_KCC_CHECK','IL','ACTIVE','NEW_BUSINESS',
        DATE '2026-01-01',DATE '2027-01-01','Kemper Financial Indemnity Company','Essential','Basic');
INSERT INTO pc.pc_driver(driver_id,policy_number,full_name,license_number,dui_count,latest_conviction_date)
VALUES ('D-IL-4001','P-IL-4001','Morgan Reed','IL-DEMO-4001',0,NULL);
INSERT INTO pc.pc_vehicle(vehicle_id,policy_number,vin,model)
VALUES ('V-IL-4001','P-IL-4001','1HGBH41JXMN109004','Fictional insured sedan');
INSERT INTO pc.pc_coverage(coverage_id,policy_number,coverage_code,limit_description,coverage_name) VALUES
 ('CV-IL-4001-BI','P-IL-4001','BI','100000/300000','Bodily injury'),
 ('CV-IL-4001-PD','P-IL-4001','PD','100000','Property damage'),
 ('CV-IL-4001-COMP','P-IL-4001','COMPREHENSIVE','ACTUAL_CASH_VALUE','Comprehensive'),
 ('CV-IL-4001-COLL','P-IL-4001','COLLISION','ACTUAL_CASH_VALUE','Collision'),
 ('CV-IL-4001-CE','P-IL-4001','CUSTOM_EQUIPMENT','5000','Custom or Additional Equipment'),
 ('CV-IL-4001-MED','P-IL-4001','MEDICAL_PAYMENTS','10000','Medical payment'),
 ('CV-IL-4001-UMBI','P-IL-4001','UMBI','100000/300000','Uninsured Motorist Bodily Injury'),
 ('CV-IL-4001-RENT','P-IL-4001','RENTAL','50_PER_DAY','Rental'),
 ('CV-IL-4001-UIMBI','P-IL-4001','UIMBI','100000/300000','Underinsured Motorist Bodily Injury');
INSERT INTO bc.bc_account(account_id,policy_number,party_key,customer_name,status)
VALUES ('BA-IL-4001','P-IL-4001','PARTY-IL-4001','Morgan Reed','CURRENT');
INSERT INTO bc.bc_invoice(invoice_id,account_id,due_date,amount,status)
VALUES ('I-IL-4001','BA-IL-4001',DATE '2026-11-30',120.00,'OPEN');
INSERT INTO bc.bc_payment(payment_id,invoice_id,amount,status)
VALUES ('PAY-IL-4001','I-IL-4001',120.00,'POSTED');
INSERT INTO cc.cc_claim(claim_number,policy_number,party_key,claimant_name,status,loss_date)
VALUES ('CL-IL-4001','P-IL-4001','PARTY-IL-4001','Morgan Reed','OPEN',DATE '2026-10-15');
INSERT INTO cc.cc_exposure(exposure_id,claim_number,vehicle_id,reserve_amount,status,exposure_type)
VALUES ('EX-IL-4001','CL-IL-4001','V-IL-4001',7500.00,'OPEN','VEHICLE_DAMAGE');
INSERT INTO cc.cc_check(check_id,exposure_id,amount,status,check_type,payment_stage,bank_name,
                        routing_number,frn,bank_account_label) VALUES
 ('CHK-IL-4001-P','EX-IL-4001',2500.00,'ISSUED','MANUAL','PARTIAL','Fictional Claims Bank',
  '071923284','70-2328/719 IL','DEMO-ONLY'),
 ('CHK-IL-4001-F','EX-IL-4001',5000.00,'ISSUED','AUTOMATIC','FINAL','Fictional Claims Bank',
  '071923284','70-2328/719 IL','DEMO-ONLY');
INSERT INTO cc.cc_check_event(event_id,check_id,sequence_no,status,event_note) VALUES
 ('EV-IL-4001-P-1','CHK-IL-4001-P',1,'AWAITING_SUBMISSION','Finish reached; check awaiting submission'),
 ('EV-IL-4001-P-2','CHK-IL-4001-P',2,'ISSUED','Post-escalation data state'),
 ('EV-IL-4001-F-1','CHK-IL-4001-F',1,'FINAL','Automatic final check data state');
INSERT INTO cc.cc_form_request(request_id,check_id,step_number,form_code,status)
VALUES ('FORM-IL-4001','CHK-IL-4001-P',3,'CHECK_DETAIL_FORM','REQUESTED');
INSERT INTO cc.cc_financial_escalation(job_id,claim_number,status,result_code)
VALUES ('ESC-IL-4001','CL-IL-4001','COMPLETED','CHECK_ISSUED');
INSERT INTO guidewire_demo_installation VALUES (2,CURRENT_TIMESTAMP);
