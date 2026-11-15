# KCC S3 claim data scenario (fictional simulation)

This scenario provisions the data states requested for a Kemper Financial Indemnity Company policy. It is a **Guidewire-style fixture**, not a KCC S3 connection or a claim/check workflow executor. It does not create real claims, request forms, run financial escalation, issue checks or authenticate to KCC.

## Data contract

`KEMPER_KCC_CHECK` selects one Illinois policy and its linked customer, driver, 17-character VIN, billing account, claim, vehicle-damage exposure and $7,500 reserve. The policy has Program `Essential`, Offering `Basic`, and nine coverage rows: bodily injury, property damage, comprehensive, collision, custom/additional equipment, medical payment, uninsured motorist bodily injury, rental and underinsured motorist bodily injury.

Two fictional checks total the reserve: a $2,500 partial check and a $5,000 automatic final check. The partial check has recorded `AWAITING_SUBMISSION` then `ISSUED` states, a requested form at step 3, and a completed escalation result. The automatic check is marked `FINAL` and `ISSUED`. Check detail rows carry the requested routing and FRN strings with a fictional bank and a demo-only account label; no real bank account is used.

The scenario architecture links 14 physical tables across Policy, Billing and Claims. It includes the check-event, form-request and escalation tables, with explicit foreign-key traversal. The existing source-to-QA workflow can subset and mask this scenario into `qa_pc`, `qa_bc` and `qa_cc`. The comparison endpoint checks keys, PII, all child-row counts and the scenario-specific fields. A workbook from a new reviewed Self-Service generation run is an export of its generated payload; this source-subset scenario is verified against QA through the demo comparison endpoint.

## Demo path

1. As an administrator, open `/guidewire-demo` and choose **Install demo**. Repeating installation upgrades the isolated fictional H2 database and adds a new published scenario architecture without deleting existing QA rows or changing earlier published designs.
2. Select **KCC S3 check data states**. Review the source case, its full coverage names and recorded check states. Open the scenario architecture.
3. Plan a governed **Subset and mask** run with the Policy, Billing and Claims targets routed to `qa_pc`, `qa_bc` and `qa_cc`. Review preflight, launch, inspect child-run counts, reconcile and certify.
4. Refresh the demo page and open the fictional insurance application in QA scope. The Policy and Claims views and the Claims API read actual QA rows. **Delivery proof** must be `PASS`; absence or a failed comparison is not a successful demo.

The KCC login requirement needs access to a real KCC S3 environment and its approved test credentials. The recorded check statuses demonstrate provisionable data states. They do not prove that clicking Finish or running a financial escalation job changes a real application's state.

## Local acceptance evidence (2026-11-14)

The updated fictional fixture installed as version 2 without clearing existing QA rows. A published 14-table scenario architecture was created, source and target schema baselines were accepted, and a governed **Subset and mask** run completed through the normal three-application DataScope fan-out: 13 Policy, 3 Billing and 9 Claims rows. Reconciliation passed, the target sample review completed, and the run was certified. The QA case was present with nine coverages, two checks and three check-history events; its data comparison passed all 47 checks. In this local installation the execution plan is ID 14; IDs on a fresh installation will differ.
