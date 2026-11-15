# GenRocket BDD → LangChain → DataConnect MCP → Test Data

**JavaScript (Node.js 22), LangChain JS, Amazon Bedrock, official MCP client SDK, GenRocket DataConnect.**

This repository is written from scratch for the workflow described in your GenRocket handover. Its purpose is to turn **test cases or BDD documents into executable synthetic-data requests** and then deliver validated output as JSON, CSV, XML, SQL INSERT, Excel `.xlsx`, fixed-width files, or API JSON.

> **Scope and truthfulness:** No software can automatically fulfill every arbitrary test scenario without knowledge of application business rules, existing environment state, or downstream data contracts. This code **executes representable scenarios**, validates the generated data, and **flags ambiguous/unsupported scenarios for review**. It does not manufacture plausible but incorrect test records.

## 1. Architecture

```text
BRD agent / Scenario agent / Human-provided BDD or test cases
                              |
           .feature / .txt / .md / .json / .csv / .xml
                        / .docx / .pdf / .xlsx
                              |
                   Ingestion + Gherkin splitting
                 (Scenario Outline → individual cases)
                              |
               LangChain JS + Amazon Bedrock
                   (requirements reasoning)
                              |
                 Strict executable TestDataPlan
            validation / mapping / review decision
                              |
                  GenRocket catalog discovery
                  and generator validation
                              |
               REST /daas/login → 60-min JWT
                              |
          Official MCP SDK / Streamable HTTP client
                      MCP tools/call:
                       generate_data
                              |
                GenRocket synthetic JSON rows
                              |
         Copy parent keys / deterministic calculations
                              |
             Business rule / field / count / RI checks
                              |
             Output adapters, manifest, S3 optional
            JSON | CSV | XML | SQL | XLSX | Fixed width
                              |
                    Test runner / CI/CD
```

**Division of responsibility:** Bedrock understands requirements; the orchestrator validates and coordinates; GenRocket actually generates all independent source field values. Foreign keys, copy fields and arithmetic may be derived from already generated values, not randomly invented by the LLM.

## 2. Requirements

- Node.js **22+** and npm
- For actual `.feature` / test-case **interpretation**: an AWS account with Amazon Bedrock model access and IAM permissions to invoke your configured model
- For actual synthetic-data **generation**: a GenRocket DataConnect org, client, enabled **Server User**, and active quota at **Org → Client → Server User** levels
- Outbound HTTPS port 443 to `dataconnect.genrocket.com` and `dataconnect-mcp.genrocket.com`
- No production data is required for the examples

The Bedrock model ID is a configurable example based on the supplied handover; **confirm the exact ID and region in your AWS account**.

## 3. Install

Linux / macOS:

```bash
unzip genrocket-bdd-agent-js.zip
cd genrocket-bdd-agent-js
npm install
cp .env.example .env
npm test
```

Windows PowerShell:

```powershell
Expand-Archive .\genrocket-bdd-agent-js.zip -DestinationPath .
Set-Location .\genrocket-bdd-agent-js
npm install
Copy-Item .env.example .env
npm test
```

To avoid accidentally checking in secrets, `.env` is excluded by `.gitignore`.

### Offline smoke test, no AWS or GenRocket needed

The `--mock` option replaces **GenRocket** with a deterministic mock. When you supply a prebuilt JSON plan, no Bedrock call is needed:

```bash
npm run smoke
# or
npm run cli -- --plan examples/banking-age.plan.json --mock --format json,csv,xml,sql
npm run cli -- --plan examples/parent-child.plan.json --mock --format json,csv
```

Generated files are written under `outputs/<job-id>/`. The response prints a manifest of output filenames. **MOCK outputs are not real GenRocket synthetic data**.

> `--mock` does **not** pretend to understand arbitrary documents. For `--file` inputs the LangChain/Bedrock planner is still required; to run wholly offline, use `--plan` with the sample JSON fixtures.

## 4. Configure Bedrock and GenRocket

Edit `.env` and set:

```dotenv
AWS_REGION=us-east-1
BEDROCK_MODEL_ID=us.anthropic.claude-sonnet-4-6

DATACONNECT_ORG_EXTERNAL_ID=YOUR_ORG_EXTERNAL_ID
DATACONNECT_CLIENT_EXTERNAL_ID=YOUR_CLIENT_EXTERNAL_ID
DATACONNECT_USER_EXTERNAL_ID=YOUR_SERVER_USER_EXTERNAL_ID
DATACONNECT_ORG_API_KEY=YOUR_ORG_API_KEY
```

For local AWS SSO use `aws configure sso`, then `aws sso login --profile your-profile`; select the profile through `AWS_PROFILE` or your normal AWS credential-chain configuration. On EC2, ECS, or EKS use IAM roles rather than static AWS access keys.

For AWS Secrets Manager instead of putting GenRocket values into `.env`:

```dotenv
DATACONNECT_SECRET_ID=prod/tdm/genrocket
```

The secret must contain JSON keys `DATACONNECT_ORG_EXTERNAL_ID`, `DATACONNECT_CLIENT_EXTERNAL_ID`, `DATACONNECT_USER_EXTERNAL_ID` and `DATACONNECT_ORG_API_KEY`. The execution role needs `secretsmanager:GetSecretValue`. Use KMS permissions when applicable.

**Important:** Your handover showed a Server User can log in but generation can fail when its **Server User quota** is missing. Confirm Org, Client and Server User quotas before running. Rotating the Org API key invalidates active integrations.

### Non-billable GenRocket connectivity check

```bash
npm run preflight
```

Checks generator and industry catalogs, REST authentication, and MCP `generate_data` discovery. It does not call `generate_data` and prints no API key or token.

## 5. Actual generation from BDD / test cases

```bash
# Parse + validate only, no GenRocket generation
npm run cli -- --file examples/banking-age.feature --dry-run

# Once the plan is correct, generate and export
npm run cli -- --file examples/banking-age.feature --format json,csv,xlsx

# Parse a Word or PDF test-case document
npm run cli -- --file /path/to/test-cases.docx --format json,xml,sql
npm run cli -- --file /path/to/test-cases.pdf --format csv
```

Accepted inputs: `.feature`, `.txt`, `.md`, `.json`, `.csv`, `.xml`, `.docx`, **text-based** `.pdf` and `.xlsx`. For **scanned PDFs**, integrate OCR first; this project deliberately does not guess text from a scan.

`Scenario Outline` example rows are expanded into independent scenarios; this prevents invalid cross-products of correlated fields such as `age=17, expected=ACCEPTED`.

A conventional plain test-case file can also be divided using lines like `Test Case ID: TC-101` and `Test Case ID: TC-102`.

## 6. HTTP API

```bash
npm start
# GET http://127.0.0.1:8088/health
```

If binding outside localhost set `HOST=0.0.0.0` **and** set a strong `SERVICE_API_KEY`. Every `/api` route is protected by an `x-api-key` header when this key exists. Add your enterprise gateway, JWT auth, TLS termination, WAF, user-level authorization and tenant isolation before exposing publicly.

Submit BDD:

```bash
curl -s http://127.0.0.1:8088/api/generate \
  -H 'Content-Type: application/json' \
  -H "x-api-key: YOUR_SERVICE_KEY" \
  -d '{"documentText":"Feature: Loan\nScenario: Underage applicant\n Given customer age 17\n When opening a savings account\n Then application is REJECTED", "format":"csv", "industry":"Banking"}'
```

**Analyze without generation**: `POST /api/analyze` with the same body. This validates the plan and returns `PLANNED` without a `generate_data` call. You can also upload a file via `POST /api/upload`, multipart form field name **`file`**.

To run an already-approved plan without invoking Bedrock:

```json
{
  "plan": { "scenarioId": "...", "title": "...", "domain": "...", "industry": "...", "cases": ["..."] },
  "formats": ["json", "csv", "xlsx"],
  "mock": false
}
```

Pass the **actual complete plan object** from `examples/banking-age.plan.json` rather than the placeholder above.

Results include `jobId`, `status`, `totalRecords`, per-case records, `files` and `outputPath`. To retrieve files:

```text
GET /api/jobs/:jobId/manifest
GET /api/jobs/:jobId/files/:filename
```

All responses are synchronous for this starter. For lengthy multi-scenario suites, move execution to SQS + ECS workers rather than holding an HTTP connection open.

## 7. TestDataPlan contract

See `examples/banking-age.plan.json` and `examples/parent-child.plan.json`. The planner emits one `scenarioId`, `title`, `domain`, `industry`, `reviewRequired`, `issues`, and independently executable `cases`. Each case includes an `expectedOutcome` (metadata, not randomly generated), one or more `entities`, their fields and validation checks.

| Field source | Meaning | Handling |
|---|---|---|
| `generator` | Named `UUIDGen`, `IndianNameGen`, etc. | Validates against live `GET /daas/generators`, sends GenRocket generator |
| `fixed` | Exact boundary/negative value | Sends `listOfOptions` with one value |
| `options` | Valid enumerated set | Sends `listOfOptions` |
| `regex` | Regex-constrained field | Sends regex to GenRocket |
| `infer` | Flexible noncritical field | Sends name/type/description for GenRocket inference |
| `reference` | Foreign key | Copies a generated parent row key in orchestration |
| `copy` | Same-row dependent field | Copies from another existing field |
| `calculate` | Simple explicit arithmetic or concat | Computes from already-generated source values |

**Relationship rule:** In `Account.customer_id`, a reference to `Customer.customer_id` results in a value selected from generated customer rows (round-robin for multiple parents). The approach maintains referential integrity but does **not** implement arbitrary entity mapping distributions. Flag more complex relationship requirements for design/review.

**Validation rule:** Fails on missing fields, incorrect count, wrong fixed values, invalid enums/regex, incorrect numeric/boolean types, failed checks, duplicate unique fields, unsupported generator names and cyclic entity dependencies.

## 8. Formats and conversion

| `--format` | Output |
|---|---|
| `json` | `data.json` with all scenarios/cases/entities and metadata |
| `csv` | One `.csv` per scenario-case-entity; includes scenario/case/expected metadata |
| `xml` | One simple dataset XML per scenario-case-entity |
| `sql` | ANSI-style SQL INSERT statements; **not directly executed** |
| `xlsx` | One Excel workbook; worksheet per case/entity |
| `fixedwidth` | Fixed-width UTF-8 text using a required profile JSON |
| `api` | Generic JSON API payload file |

Fixed-width example:

```bash
npm run cli -- --plan examples/banking-age.plan.json --mock --format fixedwidth \
  --profile examples/fixed-width.profile.json
```

When a value exceeds fixed-field width, generation fails rather than silently truncating. **EBCDIC encoding, COBOL copybooks, mainframe-specific layouts, custom XML schemas, and direct database injection require additional adapters**. To implement other formats, extend `src/formatter.js` while leaving the agent/MCP layer unchanged.

### Optional delivery to S3

```dotenv
S3_BUCKET=my-approved-tdm-test-data-bucket
S3_PREFIX=generated-data
```

Uses the AWS SDK, IAM role or AWS credential chain, and server-side AES256 encryption. Uploaded file keys are returned. Bucket policies and retention/lifecycle controls remain your responsibility.

## 9. Operational safety

- MCP v1 returns JSON inline; **receivers are not supported** over `generate_data`.
- REST uses `X-Daas-Token`; MCP uses `Authorization: Bearer JWT`. This is implemented in `src/dataconnect.js`.
- JWTs last about 60 minutes; the client proactively refreshes and reconnects.
- GenRocket quota failures may be **HTTP 200** with `{success:false}`; both REST and MCP error bodies are checked.
- `DATACONNECT_REST_FALLBACK=true` enables REST fallback **only if MCP initialization fails before tool invocation**. Never blindly retry a timed-out generation call: it may have consumed billable capacity.
- The agent **never** receives GenRocket credentials. Only validated plans are sent to GenRocket. LLM prompts must not contain production secrets or PII.
- Local file output is used by default. Review logging, disk encryption, retention and audit design for your enterprise environment.
- The API uses resource ceilings in `.env.example`: input size, number of scenarios, cases and generated records.

## 10. What is tested vs. what remains to integrate

**Verified in this project with Node.js 22 (mock mode):** unit tests for Gherkin outlines, multi-test-case splitting, plan validation, generator payload mapping, MCP response parsing, independent boundary outcomes, foreign-key integrity, data validation, format exports and failure on unsafe fixed-width truncation.

**Must be tested in your environment:** installing npm dependencies, Bedrock model invocation/availability, real GenRocket JWT + MCP connection, quota consumption, generator-specific behavior, document extraction via external libraries, Excel export, optional Secrets Manager and S3, and real banking-system data loads.

Not yet implemented: SQS workers, persistent job queue and status database, enterprise RBAC, multi-tenant segregation, idempotency keys, automatic provisioning into Oracle/SQL Server, cross-system transactions, external reference data, complex conditional entity graphs, scanned-document OCR, arbitrary proprietary formats, and complete financial/regulatory business rule packs.

## 11. Source code map

```text
src/
  api.js             Express API (JSON and multipart upload)
  cli.js             Local CLI
  documents.js       Input extraction and scenario splitting
  llm.js             LangChain + Bedrock scenario planner, retry + strict instructions
  plan.js            Validated DataPlan and GenRocket payload builder
  dataconnect.js     GenRocket auth, MCP SDK, catalog, REST fallback, mock
  validate.js        Business-rule, field and reference validation
  formatter.js       JSON/CSV/XML/SQL/XLSX/fixed-width/API output adapters
  orchestrator.js    End-to-end coordination
  cloud.js           Optional AWS Secrets Manager and S3
  preflight.js       Non-billable live connection check
  utils.js           Errors and safety helpers
examples/
  banking-age.feature
  banking-age.plan.json
  parent-child.plan.json
  fixed-width.profile.json
tests/
  orchestrator.test.js
```

## 12. References

- GenRocket DataConnect docs: https://genrocket.helpjuice.com/en_US/dataconnect-daas/dataconnect-api-guide
- GenRocket MCP endpoint: `https://dataconnect-mcp.genrocket.com/mcp`
- Official MCP TypeScript/JS SDK: https://ts.sdk.modelcontextprotocol.io/client
- LangChain AWS ChatBedrockConverse: https://reference.langchain.com/javascript/langchain-aws/ChatBedrockConverse

The precise GenRocket endpoints, server-user identity rules, 60-minute JWT, `generate_data` schema, generator discovery, quota hierarchy and MCP v1 JSON restriction were also cross-checked against the 23-page PDF and technical handover provided with this request.
