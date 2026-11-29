# Demo research and design rationale

Reviewed official vendor pages and available video descriptions/transcripts on 29 November 2026. This is feature inspiration, not independent certification, exhaustive competitor coverage or a claim to have watched every video.

| Source | Demonstrated / described approach | Implemented in this banking lab |
|---|---|---|
| [K2view TDM](https://www.k2view.com/solutions/test-data-management-tools/) | Business-entity-centric subsetting, masking, synthetic data, self-service provisioning | Complete customer with related accounts, cards, digital profile and loan; consistent identity; status subset; reviewed requests |
| [K2view product tour video](https://www.youtube.com/watch?v=ayfFWzF-NQM) | Description covers business entities, subsets, generation, reservation/versioning | Entity graph and connected delivery. We do not label plain H2 run history as reservation or virtualized versions |
| [K2view version 10 self-service video](https://www.youtube.com/watch?v=LRaDmw6IgfU) | Description highlights reusable templates and self-service/copilot | Reusable ready-to-run journeys; explicit controls. Offline demo has no copilot or GenAI claim |
| [GenRocket banking demo](https://genrocket.helpjuice.com/en_US/genrocket-solutions-4/banking-demo) | Banking-related tables and scenario-specific generated data | Funded, zero-balance, exact-balance and frozen-account generated datasets |
| [GenRocket dynamic API data generation](https://genrocket.helpjuice.com/en_US/genrocket-solutions-4/dynamic-data-generation-with-genrocket-api) | ATM deposit/transfer/withdraw testing with generated data through APIs | Connected JSON delivery, real transfer/withdraw APIs, idempotency, negative and boundary assertions. Deposits are not implemented |
| [Delphix data integration testing demo](https://www.perforce.com/resources/pdx/demo-delphix-data-integration-testing) | Transcript describes synchronized multi-source environments and repeatable tests/reset | Three schema-level systems hydrated atomically and a resettable QA target; not storage virtualization or distributed multi-vendor synchronization |
| [Delphix demo series](https://www.perforce.com/resources/pdx/delphix-platform-demo-series), [data sharing](https://www.perforce.com/resources/pdx/demo-delphix-data-sharing) | Repeatable environments, data sharing and delivery | Persistent frozen plans, downloads and cross-run traceability. No virtual DB equivalence claim |

## Presentation choices

Start in the banking application with an empty QA environment, rather than showing a configuration screen first. Explain a tester's need, then prepare and deliver connected data. Return to the bank and execute an observable business operation. End with actual API/UI test results, not only a green generation status.

Each claim should be demonstrated: source count and status → plan's masked/generated split → API import → persisted joins → transaction → saved test report. Use before/after fictional identities and show consistent values across applications. Show a negative and a replay case, so the demo demonstrates correctness rather than only a happy path.

## Scope honesty

The full Nexus platform, embedded Nexus engine workbench and fictional bank are distinct. Shared source compilation proves which engines are used; it does not imply that all full-platform governance/AI features run in the workbench. The H2 bank is portable and deterministic, not a substitute for a real Oracle/Temenos installation. Benchmarks are local observations only. Future scenarios in README are a backlog, not hidden implemented features.
