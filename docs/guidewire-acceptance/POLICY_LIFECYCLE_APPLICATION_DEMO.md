# Fictional policy lifecycle application demo

This is an **application transaction simulation**, separate from TDM Nexus data delivery. It is not Guidewire software, a Guidewire connector, or a carrier rating engine. The supplied inventory has 31 numbered rows; rows 14 and 33 each contain two materially different timing branches, so the application catalogue exposes **33 runnable variants**. Missing sequence numbers were not invented.

Open `/insurance-sim/lifecycle` from **Insurance demo → Policy lifecycle scenarios**, or from the Northline insurance application's **Lifecycle** navigation. An administrator can install/update the isolated fictional fixture, prepare a clean policy for any variant, execute its transaction, and inspect before/after policy state, power units, fee ledger, invoice or credit documents, effective and processing dates, term attribution, and application checks. **Validate all 33 variants** saves an individual result for each variant. Recent runs and JSON evidence remain in the isolated H2 demo file across backend restarts. Running a scenario never changes the existing TDM source or QA tables.

## Demonstration order

1. Show a policy sequence: select **1**, prepare and execute the AQ upload, then use **Continue this policy → 2 → 3**. The same policy number and accumulated ledger carry across the upload, addition and removal.
2. Show a backdated and an out-of-sequence change: select **8** and **9**. The effective date precedes the processing date. Scenario 9 begins with a later vehicle endorsement already posted, replays the illustrative effective-date order and posts the net difference.
3. Show a cancellation and reinstatement: **16 → 17 → 18**. The chain carries one policy and its ledger; compare the cancellation credit with the restored charge, then add a post-reinstatement unit.
4. Show **13** for five power units, the renewed term and twelve illustrative installment documents; continue to **14A** to show a prior-term adjustment. Run **14B** independently because its clean baseline includes a later endorsement already posted.
5. Show **26 → 27 → 28 → 29** for a policy change, cancellation, rewrite and endorsement. The rewrite creates a new policy number linked to the cancelled predecessor; ledger history remains visible.
6. Use **Validate all 33 variants** for the complete catalogue, then open any saved run to show its application JSON and validations. A pass means the fictional engine satisfied its stated checks; it does not certify real carrier rules.

## Illustrative financial rules

- A fictional eligible power unit costs **$360 per annual term**. These values were chosen for a reproducible demo; no insurer fee schedule was supplied.
- Proration uses remaining calendar days divided by calendar days in the effective term, with half-up cent rounding. Charges are positive and credits negative.
- A flat inception cancellation reverses the illustrative full-term unit charge. Reinstatement restores the modeled cancellation credit.
- Renewal starts a new term and divides its charge into twelve installments. Rewrite creates a new policy number linked to the cancelled predecessor.
- The displayed fee ledger total is cumulative posted illustrative charges and credits, **not** an actual billing receivable or cash balance.
- No tax, filing fee, minimum earned premium, jurisdiction-specific endorsement rule, production rating, real invoice workflow, or Guidewire job execution is represented. Customer acceptance amounts require their rating rules and SME sign-off.

## API

Authenticated readers can call `GET /api/demo/guidewire/lifecycle/scenarios`, `GET /runs` and `GET /runs/{id}` under that prefix. Demo writes require the existing administrator route permission: `POST /install`, `POST /runs` with `{ "scenarioCode": "2" }`, `POST /runs/{id}/execute`, `POST /runs/{id}/continue` with an allowed next `scenarioCode`, and `POST /runs/all`. A continuation preserves the policy snapshot and ledger, and records its parent run ID. Repeating execute on the same run returns the saved result without posting a second adjustment. Prepare a fresh run for another attempt.

## TDM boundary

The existing TDM Nexus walkthrough provisions fictional Policy, Billing and Claims source rows into QA schemas and verifies masking and links. This lifecycle workbench executes **its own fictional prepared policies** to demonstrate application-level transaction behaviour. It does not yet consume a QA policy delivered by a governed TDM task or call a Guidewire API. Present both capabilities distinctly. An end-to-end integration would need an explicit baseline-to-application contract, business rating rules, and application transaction API approval before claiming that TDM provisioned a policy which the application then changed.
