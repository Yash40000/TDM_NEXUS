# TDM Nexus insurance walkthrough for Capgemini

## What this demo proves

This is a **fictional Guidewire-style simulation**, not a Guidewire installation or a certified Guidewire connector. It gives the presenter a separate fictional insurer application with Policy, Billing and Claims workspaces, authenticated read APIs, one published cross-application Entity Architecture, three published case-specific architectures, a fictional source database, and empty QA target schemas. The QA views read actual target rows; they do not fake a successful delivery.

Open **Insurance demo** in TDM Nexus at `/guidewire-demo` to install, configure, deliver and verify data. Use **Open insurance application** to open `/insurance-sim` in another tab. The standalone portal has its own insurance navigation and no TDM Nexus shell. Select a case, switch between **Source** and **QA**, and follow the policy number across Policies, Billing and Claims. **Application API** opens the JSON response for the current case and workspace. The two pages share the same authenticated session and fictional source/QA database; the portal is a separate user experience within the same deployment, not a separate Guidewire server.

The simulator is installed from **Insurance demo** in TDM Nexus. Installation is an administrator action. It creates a separate H2 file under `data/guidewire-demo/insurance` by default, registers a read-only source connection and a QA target connection, and leaves existing user designs untouched. Override the file location with `TDM_NEXUS_GUIDEWIRE_DEMO_PATH` before first installation if needed. The installer is repeatable and never resets delivered QA rows. **Reset demo QA** removes rows only from this fictional file's QA schemas, after explicit confirmation.

The separate [policy lifecycle application demo](POLICY_LIFECYCLE_APPLICATION_DEMO.md) adds runnable fictional policy changes, cancellations, reinstatements, renewals and rewrites for the supplied power-unit inventory. Its transaction history is isolated from the TDM source and QA tables. It demonstrates application behaviour under illustrative fees; it is not evidence that TDM delivered those starting policies or that Guidewire executed the transactions.

The later **KCC S3 check data states** fixture adds a fourth scenario architecture and three Claims child tables. Its data contract and separate limits are in [KCC_KEMPER_TDM_SCENARIO.md](KCC_KEMPER_TDM_SCENARIO.md). Repeating installation upgrades the fictional file without clearing previously delivered QA rows. The original three-case acceptance results below predate this addition and are not evidence that the fourth scenario has been delivered to QA.

| Application view | Source schema | QA schema | Main records |
| --- | --- | --- | --- |
| PolicyCenter style | `pc` | `qa_pc` | customer, policy, driver, vehicle, coverage |
| BillingCenter style | `bc` | `qa_bc` | account, invoice, payment |
| ClaimCenter style | `cc` | `qa_cc` | claim, exposure, check |

The source connector is read only. The QA connector is a separate registered target using the same isolated H2 file. All names, SSNs, identifiers and financial values in the fixtures are fictional.

## Scenario coverage from the supplied workbooks

| Demo case | Workbook connection | Fixture state | Presenter check |
| --- | --- | --- | --- |
| GA DUI policy renewal | `GA - DUI Test Scenarios.xlsx`, `GA DUI` | GA renewal policy with driver DUI count 2, vehicle, BI/PD coverages, current billing account | Subset the linked policy; inspect driver and coverage rows. The workbook has a second-renewal expected-result ambiguity; obtain SME confirmation before stating an underwriting rule. |
| Failed payment and delinquency | `GA - DUI Test Scenarios.xlsx`, `PC  BC ` | GA active policy, delinquent billing account, overdue invoice, failed payment | Verify the same policy number links Policy and Billing. A payment failure is seeded as a state, not executed through a real billing integration. |
| FNOL and partial check | `Claims _TDM tool Demo.xlsx` | AZ policy, customer, vehicle, claim, open exposure with reserve, issued partial check | Verify policy number, claim and exposure chain, reserve and check amount. This is a partial-check state, not a live ClaimCenter transaction. |

The workbooks contain additional transactions and combinations. These three fixtures are representative acceptance cases; they do **not** imply every workbook row is implemented.

## Live walkthrough (about 20 minutes)

1. **Set context (1 min).** Open `/guidewire-demo`. Say clearly that Policy, Billing and Claims are simulated applications backed by fictional records. Point out source and QA are separate schemas. Install once with an administrator account if the portable demo is not already installed.
2. **Show the business request (2 min).** Choose `FNOL and partial claim check`. Open the standalone insurance application and show the policy, billing and claims workspaces and their linked policy number. Switch to **QA**. Before provisioning, the portal explicitly reports that this case is absent from QA.
3. **Discover and design (4 min).** Open the selected case's Entity Architecture. Show the three application groups, linked keys, root policy and saved `scenario_code` criterion. Open Field intelligence to show the curated masking actions for name, SSN, birth date, address and driver's licence. Review the selected rule and source column metadata; do not describe the simulation as an automatic production PII scan.
4. **Plan the QA delivery (5 min).** In **Plan & provision**, select **Subset and mask**. Target environment: QA. Route Policy to the installed `Insurance demo QA target` / `qa_pc`, Billing to the same target / `qa_bc`, and Claims to the same target / `qa_cc`. Table names map by identity. Use a root limit of 1 for the case-specific architecture, if a limit is desired. Use Insert into empty QA tables; on a repeat, first use **Reset demo QA** or deliberately choose a governed replacement plan. Capture and accept source schema baselines if preflight requests them. Review preflight, approval status, and the exact frozen plan before launch. Do not bypass a failed preflight.
5. **Monitor and verify (5 min).** Monitor all three application child runs and required table counts. Reconcile, review target samples, and certify. An evidence bookmark records counts and run evidence. **Reserve source keys** uses the selected fictional case's related source records; it does not reserve the entire delivered QA dataset. Only after completion, return to the standalone insurance application, select **QA**, and refresh. Open **Application API** to show the JSON returned by the same H2 QA rows. Then return to TDM Nexus to show **Delivery proof**: masked PII, preserved policy and customer keys, linked names and reconciled row counts. A failed or partial delivery stays visible and must not be called successful.
6. **Show self-service direction (3 min).** Open **Self-Service** and explain the governed requirement, approval, output and reservation functions that are currently available. The current requirement-driven flow is artifact oriented; it does not automatically drive this three-schema QA target. Do not claim the guided demo uses AI to run a database load.

Useful URLs (authenticated session required):

```text
GET  /api/demo/guidewire/manifest
GET  /api/demo/guidewire/cases/CLAIM_PARTIAL_CHECK?scope=SOURCE
GET  /api/demo/guidewire/cases/CLAIM_PARTIAL_CHECK?scope=QA
GET  /api/demo/guidewire/cases/CLAIM_PARTIAL_CHECK/applications/POLICY?scope=QA
GET  /api/demo/guidewire/cases/CLAIM_PARTIAL_CHECK/applications/BILLING?scope=QA
GET  /api/demo/guidewire/cases/CLAIM_PARTIAL_CHECK/applications/CLAIMS?scope=QA
GET  /api/demo/guidewire/cases/CLAIM_PARTIAL_CHECK/compare
GET  /api/demo/guidewire/cases/CLAIM_PARTIAL_CHECK/reservation-selection
POST /api/demo/guidewire/install       administrator only
POST /api/demo/guidewire/reset-qa      administrator only; fictional QA rows only
```

## Acceptance before the customer meeting

### Isolated engineering acceptance, 14 November 2026

The fixture was installed against a separate PostgreSQL 17 metadata database and an isolated H2 source/QA file, without changing the normal Scenara database. The four architectures were published. Three real governed **Subset and mask** plans completed, with all three application child runs completed in each plan. The claim case delivered 5 Policy, 2 Billing, and 3 Claims rows and passed 25/25 delivery checks. The DUI case passed 24/24 checks; delinquency passed 23/23. All three plans reconciled, their sample records were reviewed, and they were certified. A deliberate first attempt exposed an AUTO loader routing defect; the portable JDBC routing was corrected and covered by `NativeLoadRegistryTest`. The failed attempt wrote no QA rows.

This is acceptance of the fictional isolated workflow, not of a Guidewire installation. Frontend TypeScript typecheck and targeted lint passed. Browser visual inspection was interrupted when the temporary Next.js preview exhausted the available memory, so the page still needs an on-screen rehearsal on the presentation machine.

- Install the demo on the exact machine used for the presentation and confirm all four architectures are **PUBLISHED**.
- Run a governed subset/mask delivery to the QA schemas. Confirm each child run completes, inspect rejects and reconciliation, and confirm **Delivery proof = PASS** for at least the claim case. Repeat for the DUI and delinquency cases if time allows.
- Verify the demo API returns QA rows after delivery and that the source and QA names/SSNs differ while Policy, Billing and Claims links remain consistent.
- Keep a pre-recorded screenshot or response file only as a fallback; label it as recorded evidence, never as a live run.
- Ask the SMEs to clarify the GA DUI renewal expected result and which exact Guidewire Cloud/InsuranceSuite edition, API contracts and integration pattern would be in scope for a future real connector.

## Known boundaries

The app screens and APIs are read-only simulation views. This demo does not execute PolicyCenter jobs, BillingCenter payment processing, ClaimCenter check issuance, or real Guidewire Cloud APIs. Source-to-QA delivery depends on the existing Entity Architecture plan, baseline, approval and DataScope execution gates. Isolated engineering acceptance proves three fictional three-application deliveries; a live customer-server run, real Guidewire integration, full workbook coverage, synthetic generation from the workbook, and automatic Self-Service delivery to these QA schemas remain unverified or outside this demo.
