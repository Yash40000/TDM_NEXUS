# Scenara Test Studio

## Available in this increment

`/test-studio` is a separate workspace, not another Entity Architecture control panel.

- Official Cucumber Gherkin 42.0.1 parser/compiler: Feature/Rule backgrounds,
  Scenario Outlines and Examples, inherited tags, data tables, doc strings and
  supported Gherkin dialects. Every expanded case keeps source line references.
- Requirements uploaded as UTF-8 TXT/Markdown/feature files or extracted from
  PDF/DOCX (2 MB maximum; 100,000 extracted characters). Extraction does not
  call a model. Check extracted formatting. Scanned/encrypted documents need
  text extraction outside this workflow; no OCR capability is promised.
- AI proposes up to six cases from a requirement section of up to 10,000
  characters. Provider/model comes from the existing configured catalog.
  Hosted sharing requires consent. No provider fallback or application action.
  Larger documents must be split into explicitly reviewed sections; there is
  no silent truncation or claim of exhaustive coverage.
- Manual cases and editable steps, questions, classifications and source lines.
  Review requires an expected outcome and resolved questions. Editing a case
  clears review in the UI. Saving is not publishing or executing an application.
- Immutable owner-scoped revisions with hashes, history, stale-revision rejection
  and CSV/JSON export. CSV cells are formula-neutralized. Original feature text
  can be downloaded separately; it is NOT a generated automation implementation
  of edited cases. JSON/CSV contain reviewed edits.
- Independent level/objective/scenario/purpose dimensions. For example, a
  negative API integration case may belong to a regression suite. The coverage
  view reports classification counts, not measured coverage. Empty areas remain
  visibly unassessed. All application execution is explicitly unconfigured.
- Link a reviewed synthetic JSON specification, or open the existing data
  designer with the selected case prefilled. Its generator catalog, opt-in
  metadata discovery, validation and separate API-setup governance remain intact.
- Generate fixtures from a saved reviewed case and linked specification. The
  existing deterministic data engine validates them and issues repeatable receipts.
  An idempotent association retains the case/revision/data-run evidence.
  Application test status remains NOT_RUN: a valid JSON fixture is not a passed test.

## Extension contract

Suite schema version 1 contains source text/hash, cases and open questions. Cases
contain source lines, ordered typed steps with optional table/doc-string arguments,
orthogonal classifications, data needs, review state and an optional immutable data
specification reference. Persisted revisions are never overwritten.

Future adapters should add versioned, validated bindings for a specific runner,
environment and assertions; they must not accept arbitrary execution instructions
from imported documents. Keep source version, case revision, fixture receipt and
runner evidence linked. A runner result must distinguish blocked/not run, assertion
failure, infrastructure error, cancellation and pass. Existing customer test suites
should remain usable in their native framework rather than requiring BDD conversion.

## Not implemented by this increment

Managed UI/API/unit/mobile/performance/security runners, generated step definitions,
repository analysis, runtime assertion evidence, source-driven regression selection,
automated full-document coverage analysis, automated extraction/masking from a case,
and sharing suites across owners. Existing extraction/masking workflows remain
separate. Downloadable runner starters remain application-configuration templates.

Business-rule completeness and the meaning of AI source references require human
review. AI cannot create an authoritative expected result for an undocumented rule.
Reusing a data specification requires checking it actually matches the selected
case; its engine checks validate the specification, not arbitrary natural language.

## API

All endpoints are under `/api/self-service/test-studio`, with existing provision.read
and provision.run permissions. Analysis additionally requires assistant.use.

- POST `/document` multipart file: extract only; POST `/import`: deterministic BDD.
- POST `/analyze`: propose cases; POST root: save `{parentId, definition}`.
- GET root: latest owned suites; GET `/{id}` and `/{id}/history`: immutable versions.
- GET `/{id}/export?format=json|csv|source`.
- POST `/{id}/cases/{caseId}/data-runs`: existing data run request (`requestKey`,
  `mode`, `seed`, optional bounded `count`). Reuse the key after an uncertain response.
- GET `/{id}/cases/{caseId}/evidence`: associated data receipts, not test results.

## Verification and deployment

Focused checks:

```powershell
mvn.cmd '-Dforge.build.directory=target-data-spec/test-studio' '-Dtest=TestSuiteDesignTest,TestStudioServiceTest,TestStudioControllerTest,ScenarioDataServiceTest' test
cd frontend
npx.cmd tsc --noEmit --incremental false
npx.cmd playwright test --config=playwright.self-service.config.ts test-studio.spec.ts
```

Browser tests use mocked API responses; backend tests separately exercise parsing,
AI-output validation, owner isolation, real fixture generation, receipts and H2
persistence in PostgreSQL mode. These are not evidence of a live hosted-model call.
The updated backend must run Flyway V111 before the UI can save suites. The banking
feature example is bundled in the UI; clicking it imports fictional scenarios into
a draft, and Save suite persists it for that user. No customer database is modified.

For this workspace the verified package is
`target-data-spec/test-studio/forgetdm-1.0.0.jar`. Restart from the same terminal
that holds your working database and AI environment variables; do not replace
those settings with the example environment file. After stopping the old backend,
run from the repository root:

```powershell
& "C:\Program Files\Eclipse Adoptium\jdk-21.0.11.10-hotspot\bin\java.exe" -Xmx768m -jar .\target-data-spec\test-studio\forgetdm-1.0.0.jar
```

The existing frontend development server picks up the new page. No restart of the
database or changes to customer application schemas are required.
