# Document tool and test-project library verification

Workspace: canonical C: ForgeTDM repository. September 9, 2026.
Existing unrelated modifications/deletions were preserved; no commit or push made.

## Passed

- 81 focused Java tests: agent service, attachments, document extraction/search,
  graph compiler, flow execution, Python export, test-project archive and permissions.
  Includes IF/ELSE, bounded repeat completion/exhaustion, explicit human-review resume,
  separate tool connections and Markdown search without an application HTTP call.
- 27 standalone Python runtime tests, including model-requested document retrieval
  with citations. Provider responses were mocked; no paid model/account calls.
- Frontend TypeScript check: `tsc --noEmit --incremental false -p tsconfig.codex-check.json`.
- Four focused mocked-API browser checks: Markdown attachment/upload separation,
  compact editable chat, dismiss/reopen validation, test-library search/download.
- Actual downloadable Playwright starter: browser-content and GET-status tests
  against a temporary fictional loopback fixture using installed Edge. Both passed.
- Visual inspection of the test-library screenshot, mocked catalog data.
- Backend management health returned UP; frontend `/test-library` returned HTTP 200.
  Updated frontend 3000 and backend 8088 were left running.

## Verification caveats

- Initial starter browser run could not find bundled Chromium (API test passed).
  Explicit installed-browser selection was added, then Edge verification passed.
- One browser regression rerun encountered `ERR_NETWORK_IO_SUSPENDED` on initial
  navigation. An unchanged rerun subsequently passed all four checks. Retain this
  environment failure distinction; do not describe it as a fixed application defect.
- Initial failed starter artifacts were moved from source resources into
  `frontend/test-results/test-template-initial-browser-check`, not deleted.
  Successful starter artifacts are in `frontend/test-results/test-template-verified`.
- WebdriverIO, Selenium/Grid and k6 projects were packaged and archive-tested, but
  their engines were NOT installed or executed. No performance load was generated.
- Gmail/Outlook/Teams/Tavily/Firecrawl presets are HTTP templates, not verified native
  OAuth integrations. No external account operations, token acquisition or refresh.
- The test library is download-only. No managed worker, DB testing node, test result
  ingestion or automatic entity fixture provisioning is claimed.
- Markdown retrieval is bounded lexical search, not a persistent vector index or
  model training. Selected evidence is subject to hosted sharing/privacy controls.

See `docs/enterprise/UNIFIED_TEST_AUTOMATION_ROADMAP.md` for the implementation gates.
